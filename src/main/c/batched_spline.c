#include <immintrin.h>
#include <math.h>
#include <stdbool.h>
#include <stdint.h>
#include <string.h>

enum {
    LANES = 8,
    BATCH_CAPACITY = 64,
    MAX_NODES = 64,
    MAX_RESULT_SLOTS = 64,
    LEFT_EXTRAPOLATION = 255,
    CHILD_ID_MASK = MAX_NODES - 1,
    RESULT_SLOT_MASK = MAX_RESULT_SLOTS - 1,
    RESULT_SLOT_SHIFT = 16,
};

// Layout shared with BatchedSpline.NativeProgram. Table offsets are in floats.
struct spline_node {
    uint32_t coordinate;
    uint32_t knot_count;
    uint32_t result_slot;
    uint32_t table_offset;
    uint32_t has_children;
};

_Static_assert(sizeof(struct spline_node) == 5 * sizeof(uint32_t), "unexpected node layout");
_Static_assert(sizeof(float) == sizeof(uint32_t), "expected 32-bit floats");

__attribute__((visibility("default"), target("arch=x86-64")))
int c2me_batched_spline_supported(void) {
    return __builtin_cpu_supports("x86-64-v3");
}

static size_t padded_count(size_t count) {
    return (count + LANES - 1) & ~(size_t)(LANES - 1);
}

static uint32_t float_bits(float value) {
    uint32_t bits;
    memcpy(&bits, &value, sizeof(bits));
    return bits;
}

static inline __m256 lookup(const float *table, __m256 low, __m256 high, __m256i index, int table_vectors) {
    if (table_vectors == 1) {
        return _mm256_permutevar8x32_ps(low, index);
    }
    if (table_vectors == 2) {
        const __m256i upper = _mm256_cmpgt_epi32(index, _mm256_set1_epi32(LANES - 1));
        return _mm256_blendv_ps(_mm256_permutevar8x32_ps(low, index),
                               _mm256_permutevar8x32_ps(high, index), _mm256_castsi256_ps(upper));
    }
    return _mm256_i32gather_ps(table, index, sizeof(float));
}

static inline __m256i request_endpoints(__m256i requests, __m256 endpoints, __m256 valid) {
    const __m256 encoded = _mm256_and_ps(valid, _mm256_cmp_ps(endpoints, endpoints, _CMP_UNORD_Q));
    const __m256i mask = _mm256_castps_si256(encoded);
    const __m256i ids = _mm256_castps_si256(endpoints);
    const __m256i id_mask = _mm256_set1_epi64x(CHILD_ID_MASK);
    // Each 64-bit lane contains the child IDs from two adjacent float lanes.
    const __m256i low = _mm256_sllv_epi64(_mm256_and_si256(mask, _mm256_set1_epi64x(1)),
                                         _mm256_and_si256(ids, id_mask));
    const __m256i high = _mm256_sllv_epi64(_mm256_srli_epi64(mask, 63),
                                          _mm256_and_si256(_mm256_srli_epi64(ids, 32), id_mask));
    return _mm256_or_si256(requests, _mm256_or_si256(low, high));
}

// Specialize the lookup strategy once per node. Both table vectors stay live across the search.
static __attribute__((always_inline)) inline uint64_t prepare_knots(
        const struct spline_node *node, const float *locations, const float *endpoints,
        const float *coordinates, uint8_t *buckets, size_t count, int table_vectors) {
    const bool has_children = node->has_children != 0;
    const __m256 location_low = table_vectors >= 1 ? _mm256_load_ps(locations) : _mm256_setzero_ps();
    const __m256 location_high = table_vectors == 2 ? _mm256_load_ps(locations + LANES) : _mm256_setzero_ps();
    const __m256 endpoint_low = has_children && table_vectors >= 1 ? _mm256_load_ps(endpoints) : _mm256_setzero_ps();
    const __m256 endpoint_high = has_children && table_vectors == 2 ? _mm256_load_ps(endpoints + LANES) : _mm256_setzero_ps();
    const unsigned last = node->knot_count - 1;
    const __m256 first_location = _mm256_set1_ps(last == LEFT_EXTRAPOLATION ? -INFINITY : locations[0]);
    const unsigned steps = 32u - (unsigned)__builtin_clz(last);
    const __m256i last_knot = _mm256_set1_epi32((int)last);
    const __m256i one = _mm256_set1_epi32(1);
    __m256i requests = _mm256_setzero_si256();

    for (size_t group = 0; group < count; group += LANES) {
        const __m256 input = _mm256_loadu_ps(coordinates + group);
        __m256i left = _mm256_setzero_si256();
        __m256i right = last_knot;
        for (unsigned step = 0; step < steps; ++step) {
            const __m256i middle = _mm256_srli_epi32(_mm256_add_epi32(_mm256_add_epi32(left, right), one), 1);
            const __m256 pivot = lookup(locations, location_low, location_high, middle, table_vectors);
            const __m256i go_left = _mm256_castps_si256(_mm256_cmp_ps(input, pivot, _CMP_LT_OQ));
            left = _mm256_blendv_epi8(middle, left, go_left);
            right = _mm256_blendv_epi8(right, _mm256_sub_epi32(middle, one), go_left);
        }

        const __m256i below_first = _mm256_castps_si256(_mm256_cmp_ps(input, first_location, _CMP_LT_OQ));
        const __m256i bucket = _mm256_blendv_epi8(left, _mm256_set1_epi32(LEFT_EXTRAPOLATION), below_first);
        const __m128i packed = _mm_packus_epi32(_mm256_castsi256_si128(bucket), _mm256_extracti128_si256(bucket, 1));
        _mm_storel_epi64((__m128i_u *)(buckets + group), _mm_packus_epi16(packed, packed));

        if (has_children) {
            const __m256i extrapolate = _mm256_or_si256(below_first, _mm256_cmpeq_epi32(left, last_knot));
            const __m256i next = _mm256_add_epi32(left, _mm256_andnot_si256(extrapolate, one));
            const __m256 valid = _mm256_cmp_ps(input, input, _CMP_ORD_Q);
            requests = request_endpoints(requests, lookup(endpoints, endpoint_low, endpoint_high, left, table_vectors), valid);
            requests = request_endpoints(requests, lookup(endpoints, endpoint_low, endpoint_high, next, table_vectors), valid);
        }
    }

    const __m128i halves = _mm_or_si128(_mm256_castsi256_si128(requests), _mm256_extracti128_si256(requests, 1));
    return (uint64_t)_mm_cvtsi128_si64(_mm_or_si128(halves, _mm_srli_si128(halves, 8)));
}

static inline __m256 resolve_endpoints(__m256 endpoints, const float *results, __m256i positions, __m256 valid) {
    const __m256 children = _mm256_and_ps(valid, _mm256_cmp_ps(endpoints, endpoints, _CMP_UNORD_Q));
    const __m256i slots = _mm256_and_si256(_mm256_srli_epi32(_mm256_castps_si256(endpoints), RESULT_SLOT_SHIFT),
                                           _mm256_set1_epi32(RESULT_SLOT_MASK));
    const __m256i indexes = _mm256_or_si256(_mm256_slli_epi32(slots, 6), positions);
    return _mm256_mask_i32gather_ps(endpoints, results, indexes, children, sizeof(float));
}

static void evaluate_knots(const struct spline_node *node, const float *locations, const float *derivatives,
                           const float *endpoints, const float *coordinates, const uint8_t *buckets,
                           const float *results, float *output, size_t count) {
    const __m256i one = _mm256_set1_epi32(1);
    const __m256i lanes = _mm256_setr_epi32(0, 1, 2, 3, 4, 5, 6, 7);
    const __m256i last = _mm256_set1_epi32((int)node->knot_count - 1);
    for (size_t group = 0; group < count; group += LANES) {
        const __m256 input = _mm256_loadu_ps(coordinates + group);
        const __m256i bucket = _mm256_cvtepu8_epi32(_mm_loadl_epi64((const __m128i_u *)(buckets + group)));
        const __m256i at_last = _mm256_cmpeq_epi32(bucket, last);
        // A 256-knot spline uses bucket 255 for its last knot.
        const __m256i below_first = _mm256_andnot_si256(at_last, _mm256_cmpeq_epi32(bucket, _mm256_set1_epi32(LEFT_EXTRAPOLATION)));
        const __m256i extrapolate = _mm256_or_si256(at_last, below_first);
        const __m256i left = _mm256_andnot_si256(below_first, bucket);
        const __m256i right = _mm256_add_epi32(left, _mm256_andnot_si256(extrapolate, one));
        const __m256 x1 = _mm256_i32gather_ps(locations, left, sizeof(float));
        const __m256 x2 = _mm256_i32gather_ps(locations, right, sizeof(float));
        const __m256 d1 = _mm256_i32gather_ps(derivatives, left, sizeof(float));
        const __m256 d2 = _mm256_i32gather_ps(derivatives, right, sizeof(float));
        __m256 y1 = _mm256_i32gather_ps(endpoints, left, sizeof(float));
        __m256 y2 = _mm256_i32gather_ps(endpoints, right, sizeof(float));
        if (node->has_children) {
            const __m256i positions = _mm256_add_epi32(lanes, _mm256_set1_epi32((int)group));
            const __m256 valid = _mm256_cmp_ps(input, input, _CMP_ORD_Q);
            y1 = resolve_endpoints(y1, results, positions, valid);
            y2 = resolve_endpoints(y2, results, positions, valid);
        }

        const __m256 distance = _mm256_sub_ps(input, x1);
        const __m256 width = _mm256_sub_ps(x2, x1);
        const __m256 t = _mm256_div_ps(distance, width);
        const __m256 delta = _mm256_sub_ps(y2, y1);
        const __m256 a = _mm256_sub_ps(_mm256_mul_ps(d1, width), delta);
        const __m256 b = _mm256_add_ps(_mm256_mul_ps(_mm256_xor_ps(d2, _mm256_set1_ps(-0.0f)), width), delta);
        const __m256 linear = _mm256_add_ps(y1, _mm256_mul_ps(t, delta));
        const __m256 correction = _mm256_mul_ps(_mm256_mul_ps(t, _mm256_sub_ps(_mm256_set1_ps(1.0f), t)),
                                                _mm256_add_ps(a, _mm256_mul_ps(t, _mm256_sub_ps(b, a))));
        const __m256 zero_derivative = _mm256_cmp_ps(d1, _mm256_setzero_ps(), _CMP_EQ_OQ);
        const __m256 outside = _mm256_blendv_ps(_mm256_add_ps(y1, _mm256_mul_ps(d1, distance)), y1, zero_derivative);
        // Both endpoints can use the output slot. Finish the loads before storing this group.
        _mm256_storeu_ps(output + group, _mm256_blendv_ps(_mm256_add_ps(linear, correction), outside,
                                                        _mm256_castsi256_ps(extrapolate)));
    }
}

static void evaluate_one_knot(bool has_children, float location, float derivative, float endpoint,
                              const float *coordinates, const float *results, float *output, size_t count) {
    const float *child = NULL;
    if (has_children) {
        const unsigned slot = (float_bits(endpoint) >> RESULT_SLOT_SHIFT) & RESULT_SLOT_MASK;
        child = results + slot * BATCH_CAPACITY;
    }
    for (size_t group = 0; group < count; group += LANES) {
        __m256 result = child ? _mm256_loadu_ps(child + group) : _mm256_set1_ps(endpoint);
        if (derivative != 0.0f) {
            const __m256 distance = _mm256_sub_ps(_mm256_loadu_ps(coordinates + group), _mm256_set1_ps(location));
            result = _mm256_add_ps(result, _mm256_mul_ps(_mm256_set1_ps(derivative), distance));
        }
        _mm256_storeu_ps(output + group, result);
    }
}

__attribute__((visibility("default")))
void c2me_batched_spline_fill(const struct spline_node *nodes, const float *tables, uint32_t node_count,
                             uint32_t batch_capacity, const float *coordinates, uint32_t sample_count, float *output) {
    const size_t coordinate_stride = padded_count(sample_count);
    uint8_t buckets[MAX_NODES][BATCH_CAPACITY];
    _Alignas(32) float results[MAX_RESULT_SLOTS * BATCH_CAPACITY];

    for (size_t base = 0; base < sample_count; base += batch_capacity) {
        const size_t remaining = sample_count - base;
        const size_t count = remaining < batch_capacity ? remaining : batch_capacity;
        const size_t lanes = padded_count(count);
        uint64_t requested = UINT64_C(1) << (node_count - 1);
        uint64_t pending = requested;

        // Parents add requests in reverse schedule order. Children always have smaller IDs.
        while (pending) {
            const unsigned id = 63u - (unsigned)__builtin_clzll(pending);
            const struct spline_node *node = nodes + id;
            const float *locations = tables + node->table_offset;
            const size_t stride = padded_count(node->knot_count);
            const float *endpoints = locations + 2 * stride;
            const float *input = coordinates + node->coordinate * coordinate_stride + base;
            if (node->knot_count == 1) {
                if (node->has_children) {
                    requested |= UINT64_C(1) << (float_bits(endpoints[0]) & CHILD_ID_MASK);
                }
            } else if (node->knot_count <= LANES) {
                requested |= prepare_knots(node, locations, endpoints, input, buckets[id], lanes, 1);
            } else if (node->knot_count <= 2 * LANES) {
                requested |= prepare_knots(node, locations, endpoints, input, buckets[id], lanes, 2);
            } else {
                requested |= prepare_knots(node, locations, endpoints, input, buckets[id], lanes, 0);
            }
            pending = requested & ((UINT64_C(1) << id) - 1);
        }

        while (requested) {
            const unsigned id = (unsigned)__builtin_ctzll(requested);
            requested &= requested - 1;
            const struct spline_node *node = nodes + id;
            const float *locations = tables + node->table_offset;
            const size_t stride = padded_count(node->knot_count);
            const float *derivatives = locations + stride;
            const float *endpoints = derivatives + stride;
            const float *input = coordinates + node->coordinate * coordinate_stride + base;
            // The root writes directly into the padded output buffer owned by Java.
            float *destination = id == node_count - 1 ? output + base : results + node->result_slot * BATCH_CAPACITY;
            if (node->knot_count == 1) {
                evaluate_one_knot(node->has_children != 0, locations[0], derivatives[0], endpoints[0], input, results,
                                  destination, lanes);
            } else {
                evaluate_knots(node, locations, derivatives, endpoints, input, buckets[id], results, destination, lanes);
            }
        }
    }
}
