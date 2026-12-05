#ifndef C2ME_BATCHED_SPLINE_KERNEL_H
#define C2ME_BATCHED_SPLINE_KERNEL_H

#include <immintrin.h>
#include <math.h>
#include <stdbool.h>
#include <stdint.h>
#include <string.h>

enum {
    LANES = 8,
    RESULT_STRIDE = 64,
    LEFT_EXTRAPOLATION = 255,
    CHILD_ID_MASK = 63,
    RESULT_SLOT_MASK = 63,
    RESULT_SLOT_SHIFT = 16,
};

_Static_assert(sizeof(float) == sizeof(uint32_t), "expected 32-bit floats");

#define INLINE_KERNEL static inline __attribute__((always_inline))

struct knot_table {
    const float *values;
    __m256 low;
    __m256 high;
};

struct knot_interval {
    __m256i left;
    __m256i right;
    __m256i extrapolate;
};

struct knot_pair {
    __m256 left;
    __m256 right;
};

static inline size_t padded_count(size_t count) {
    return (count + LANES - 1) & ~(size_t)(LANES - 1);
}

static inline unsigned search_steps(unsigned count) {
    return 32u - (unsigned)__builtin_clz(count - 1);
}

static inline uint32_t float_bits(float value) {
    uint32_t bits;
    __builtin_memcpy_inline(&bits, &value, sizeof(bits));
    return bits;
}

INLINE_KERNEL struct knot_table load_table(const float *values, unsigned vectors) {
    return (struct knot_table) {
        values,
        vectors >= 1 ? _mm256_load_ps(values) : _mm256_setzero_ps(),
        vectors == 2 ? _mm256_load_ps(values + LANES) : _mm256_setzero_ps(),
    };
}

INLINE_KERNEL __m256 lookup(struct knot_table table, __m256i index, unsigned vectors) {
    if (vectors == 1) {
        return _mm256_permutevar8x32_ps(table.low, index);
    }
    if (vectors == 2) {
        const __m256i upper = _mm256_cmpgt_epi32(index, _mm256_set1_epi32(LANES - 1));
        return _mm256_blendv_ps(_mm256_permutevar8x32_ps(table.low, index),
                               _mm256_permutevar8x32_ps(table.high, index), _mm256_castsi256_ps(upper));
    }
    return _mm256_i32gather_ps(table.values, index, sizeof(float));
}

INLINE_KERNEL struct knot_pair lookup_pair(struct knot_table table, struct knot_interval selected,
                                          unsigned vectors, bool gather_pairs) {
    if (!gather_pairs) {
        return (struct knot_pair) {lookup(table, selected.left, vectors), lookup(table, selected.right, vectors)};
    }

    // Arrange lanes as [0,1,4,5 | 2,3,6,7] so the shuffles restore sample order.
    const __m256i reordered = _mm256_permute4x64_epi64(selected.left, _MM_SHUFFLE(3, 1, 2, 0));
    const __m128i low_index = _mm256_castsi256_si128(reordered);
    const __m128i high_index = _mm256_extracti128_si256(reordered, 1);
    // AVX2 loads both float bit patterns at once. The index scale remains one float.
    const long long *pairs = (const long long *)table.values;
    const __m256 low = _mm256_castsi256_ps(_mm256_i32gather_epi64(pairs, low_index, sizeof(float)));
    const __m256 high = _mm256_castsi256_ps(_mm256_i32gather_epi64(pairs, high_index, sizeof(float)));
    return (struct knot_pair) {
        _mm256_shuffle_ps(low, high, _MM_SHUFFLE(2, 0, 2, 0)),
        _mm256_shuffle_ps(low, high, _MM_SHUFFLE(3, 1, 3, 1)),
    };
}

INLINE_KERNEL void bisect(__m256 input, struct knot_table table, unsigned vectors, __m256i *left, __m256i *right) {
    const __m256i one = _mm256_set1_epi32(1);
    const __m256i middle = _mm256_srli_epi32(_mm256_add_epi32(_mm256_add_epi32(*left, *right), one), 1);
    const __m256 pivot = lookup(table, middle, vectors);
    const __m256i go_left = _mm256_castps_si256(_mm256_cmp_ps(input, pivot, _CMP_LT_OQ));
    *left = _mm256_blendv_epi8(middle, *left, go_left);
    *right = _mm256_blendv_epi8(*right, _mm256_sub_epi32(middle, one), go_left);
}

INLINE_KERNEL __m256i find_left(__m256 input, struct knot_table table, __m256i last, unsigned vectors, unsigned steps) {
    __m256i left = _mm256_setzero_si256();
    __m256i right = last;
    if (vectors != 0) {
        // Dispatch supplies a constant exact trip count for every small table.
        switch (steps) {
            case 4: bisect(input, table, vectors, &left, &right); __attribute__((fallthrough));
            case 3: bisect(input, table, vectors, &left, &right); __attribute__((fallthrough));
            case 2: bisect(input, table, vectors, &left, &right); __attribute__((fallthrough));
            case 1: bisect(input, table, vectors, &left, &right);
        }
    } else {
#pragma clang loop unroll(disable)
        for (unsigned step = 0; step < steps; ++step) {
            bisect(input, table, 0, &left, &right);
        }
    }
    return left;
}

static inline struct knot_interval interval(__m256i left, __m256i below_first, __m256i last) {
    const __m256i extrapolate = _mm256_or_si256(below_first, _mm256_cmpeq_epi32(left, last));
    const __m256i next = _mm256_add_epi32(left, _mm256_andnot_si256(extrapolate, _mm256_set1_epi32(1)));
    return (struct knot_interval) {left, next, extrapolate};
}

static inline __m256 first_location(const float *locations, unsigned knot_count) {
    // Bucket 255 belongs to the actual last knot when the compiler allows 256 knots.
    return _mm256_set1_ps(knot_count - 1 == LEFT_EXTRAPOLATION ? -INFINITY : locations[0]);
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

INLINE_KERNEL uint64_t prepare_knots(unsigned knot_count, const float *locations, const float *endpoints,
                                    const float *coordinates, uint8_t *buckets, size_t groups,
                                    unsigned vectors, unsigned steps) {
    const struct knot_table location_table = load_table(locations, vectors);
    const struct knot_table endpoint_table = load_table(endpoints, vectors);
    const __m256 first = first_location(locations, knot_count);
    const __m256i last = _mm256_set1_epi32((int)knot_count - 1);
    __m256i requests = _mm256_setzero_si256();
    for (size_t group = 0; group < groups; ++group) {
        const size_t offset = group * LANES;
        const __m256 input = _mm256_loadu_ps(coordinates + offset);
        const __m256i left = find_left(input, location_table, last, vectors, steps);
        const __m256i below_first = _mm256_castps_si256(_mm256_cmp_ps(input, first, _CMP_LT_OQ));
        const __m256i bucket = _mm256_blendv_epi8(left, _mm256_set1_epi32(LEFT_EXTRAPOLATION), below_first);
        const __m128i packed = _mm_packus_epi32(_mm256_castsi256_si128(bucket), _mm256_extracti128_si256(bucket, 1));
        _mm_storel_epi64((__m128i_u *)(buckets + offset), _mm_packus_epi16(packed, packed));

        const struct knot_interval selected = interval(left, below_first, last);
        const __m256 valid = _mm256_cmp_ps(input, input, _CMP_ORD_Q);
        requests = request_endpoints(requests, lookup(endpoint_table, selected.left, vectors), valid);
        requests = request_endpoints(requests, lookup(endpoint_table, selected.right, vectors), valid);
    }
    const __m128i halves = _mm_or_si128(_mm256_castsi256_si128(requests), _mm256_extracti128_si256(requests, 1));
    return (uint64_t)_mm_cvtsi128_si64(_mm_or_si128(halves, _mm_srli_si128(halves, 8)));
}

INLINE_KERNEL uint64_t prepare_two_knots(const float *locations, const float *endpoints,
                                        const float *coordinates, size_t groups) {
    const __m256 first = _mm256_set1_ps(locations[0]);
    const __m256 last = _mm256_set1_ps(locations[1]);
    const uint64_t left_child = isnan(endpoints[0]) ? UINT64_C(1) << (float_bits(endpoints[0]) & CHILD_ID_MASK) : 0;
    const uint64_t right_child = isnan(endpoints[1]) ? UINT64_C(1) << (float_bits(endpoints[1]) & CHILD_ID_MASK) : 0;
    __m256 need_left = _mm256_setzero_ps();
    __m256 need_right = _mm256_setzero_ps();
    for (size_t group = 0; group < groups; ++group) {
        const __m256 input = _mm256_loadu_ps(coordinates + group * LANES);
        // Ordered comparisons skip NaN padding. Interior lanes request both endpoints.
        if (left_child) need_left = _mm256_or_ps(need_left, _mm256_cmp_ps(input, last, _CMP_LT_OQ));
        if (right_child) need_right = _mm256_or_ps(need_right, _mm256_cmp_ps(input, first, _CMP_GE_OQ));
    }
    return (_mm256_movemask_ps(need_left) ? left_child : 0)
           | (_mm256_movemask_ps(need_right) ? right_child : 0);
}

static inline __m256 resolve_endpoints(__m256 endpoints, const float *results, __m256i positions, __m256 valid) {
    const __m256 children = _mm256_and_ps(valid, _mm256_cmp_ps(endpoints, endpoints, _CMP_UNORD_Q));
    const __m256i slots = _mm256_and_si256(_mm256_srli_epi32(_mm256_castps_si256(endpoints), RESULT_SLOT_SHIFT),
                                           _mm256_set1_epi32(RESULT_SLOT_MASK));
    const __m256i indexes = _mm256_add_epi32(_mm256_mullo_epi32(slots, _mm256_set1_epi32(RESULT_STRIDE)), positions);
    return _mm256_mask_i32gather_ps(endpoints, results, indexes, children, sizeof(float));
}

INLINE_KERNEL __m256 interpolate(__m256 distance, __m256 width, struct knot_pair derivatives, struct knot_pair endpoints) {
    const __m256 t = _mm256_div_ps(distance, width);
    const __m256 delta = _mm256_sub_ps(endpoints.right, endpoints.left);
    const __m256 a = _mm256_sub_ps(_mm256_mul_ps(derivatives.left, width), delta);
    const __m256 b = _mm256_add_ps(_mm256_mul_ps(_mm256_xor_ps(derivatives.right, _mm256_set1_ps(-0.0f)), width), delta);
    const __m256 linear = _mm256_add_ps(endpoints.left, _mm256_mul_ps(t, delta));
    const __m256 correction = _mm256_mul_ps(_mm256_mul_ps(t, _mm256_sub_ps(_mm256_set1_ps(1.0f), t)),
                                            _mm256_add_ps(a, _mm256_mul_ps(t, _mm256_sub_ps(b, a))));
    return _mm256_add_ps(linear, correction);
}

INLINE_KERNEL __m256 extrapolate(__m256 distance, __m256 derivative, __m256 endpoint) {
    const __m256 zero_derivative = _mm256_cmp_ps(derivative, _mm256_setzero_ps(), _CMP_EQ_OQ);
    return _mm256_blendv_ps(_mm256_add_ps(endpoint, _mm256_mul_ps(derivative, distance)), endpoint, zero_derivative);
}

INLINE_KERNEL __m256 resolve_two_knot_endpoint(float endpoint, const float *results, size_t offset, __m256 needed) {
    if (isnan(endpoint)) {
        const unsigned slot = (float_bits(endpoint) >> RESULT_SLOT_SHIFT) & RESULT_SLOT_MASK;
        return _mm256_maskload_ps(results + slot * RESULT_STRIDE + offset, _mm256_castps_si256(needed));
    }
    return _mm256_set1_ps(endpoint);
}

INLINE_KERNEL void evaluate_two_knots(const float *locations, const float *derivatives, const float *endpoints,
                                     const float *coordinates, const float *results, float *output, size_t groups) {
    const __m256 first = _mm256_set1_ps(locations[0]);
    const __m256 last = _mm256_set1_ps(locations[1]);
    const __m256 width = _mm256_sub_ps(last, first);
    const struct knot_pair d = {_mm256_set1_ps(derivatives[0]), _mm256_set1_ps(derivatives[1])};
    for (size_t group = 0; group < groups; ++group) {
        const size_t offset = group * LANES;
        const __m256 input = _mm256_loadu_ps(coordinates + offset);
        const __m256 need_left = _mm256_cmp_ps(input, last, _CMP_LT_OQ);
        const __m256 need_right = _mm256_cmp_ps(input, first, _CMP_GE_OQ);
        // Read both endpoints before writing a result that can reuse a child's slot.
        const struct knot_pair y = {resolve_two_knot_endpoint(endpoints[0], results, offset, need_left),
                                    resolve_two_knot_endpoint(endpoints[1], results, offset, need_right)};
        const __m256 distance = _mm256_sub_ps(input, first);
        const __m256 inside = interpolate(distance, width, d, y);
        const __m256 below = extrapolate(distance, d.left, y.left);
        const __m256 above = extrapolate(_mm256_sub_ps(input, last), d.right, y.right);
        const __m256 left = _mm256_blendv_ps(below, inside, need_right);
        _mm256_storeu_ps(output + offset, _mm256_blendv_ps(above, left, need_left));
    }
}

INLINE_KERNEL void evaluate_knots(unsigned knot_count, const float *locations, const float *derivatives,
                                 const float *endpoints, const float *coordinates, const uint8_t *buckets,
                                 const float *results, float *output, size_t groups, bool has_children, bool gather_pairs,
                                 unsigned vectors, unsigned steps) {
    const struct knot_table location_table = load_table(locations, vectors);
    const struct knot_table derivative_table = load_table(derivatives, vectors);
    const struct knot_table endpoint_table = load_table(endpoints, vectors);
    const __m256 first = first_location(locations, knot_count);
    const __m256i last = _mm256_set1_epi32((int)knot_count - 1);
    const __m256i lanes = _mm256_setr_epi32(0, 1, 2, 3, 4, 5, 6, 7);

    for (size_t group = 0; group < groups; ++group) {
        const size_t offset = group * LANES;
        const __m256 input = _mm256_loadu_ps(coordinates + offset);
        __m256i left;
        __m256i below_first;
        if (has_children) {
            const __m256i bucket = _mm256_cvtepu8_epi32(_mm_loadl_epi64((const __m128i_u *)(buckets + offset)));
            const __m256i at_last = _mm256_cmpeq_epi32(bucket, last);
            below_first = _mm256_andnot_si256(at_last, _mm256_cmpeq_epi32(bucket, _mm256_set1_epi32(LEFT_EXTRAPOLATION)));
            left = _mm256_andnot_si256(below_first, bucket);
        } else {
            left = find_left(input, location_table, last, vectors, steps);
            below_first = _mm256_castps_si256(_mm256_cmp_ps(input, first, _CMP_LT_OQ));
        }
        const struct knot_interval selected = interval(left, below_first, last);
        const struct knot_pair x = lookup_pair(location_table, selected, vectors, gather_pairs);
        const struct knot_pair d = lookup_pair(derivative_table, selected, vectors, gather_pairs);
        struct knot_pair y = lookup_pair(endpoint_table, selected, vectors, gather_pairs);
        if (has_children) {
            const __m256i positions = _mm256_add_epi32(lanes, _mm256_set1_epi32((int)offset));
            const __m256 valid = _mm256_cmp_ps(input, input, _CMP_ORD_Q);
            // Preparation requests only the active endpoint of an extrapolated lane.
            const __m256 valid_right = gather_pairs
                    ? _mm256_andnot_ps(_mm256_castsi256_ps(selected.extrapolate), valid) : valid;
            y.left = resolve_endpoints(y.left, results, positions, valid);
            y.right = resolve_endpoints(y.right, results, positions, valid_right);
        }

        const __m256 distance = _mm256_sub_ps(input, x.left);
        const __m256 width = _mm256_sub_ps(x.right, x.left);
        const __m256 inside = interpolate(distance, width, d, y);
        const __m256 outside = extrapolate(distance, d.left, y.left);
        // The output slot can also hold a child result. Load both endpoints before writing it.
        _mm256_storeu_ps(output + offset, _mm256_blendv_ps(inside, outside,
                                                        _mm256_castsi256_ps(selected.extrapolate)));
    }
}

INLINE_KERNEL void evaluate_one_knot(bool has_children, float location, float derivative, float endpoint,
                                    const float *coordinates, const float *results, float *output, size_t groups) {
    const float *child = NULL;
    if (has_children) {
        const unsigned slot = (float_bits(endpoint) >> RESULT_SLOT_SHIFT) & RESULT_SLOT_MASK;
        child = results + slot * RESULT_STRIDE;
    }
    for (size_t group = 0; group < groups; ++group) {
        const size_t offset = group * LANES;
        __m256 result = has_children ? _mm256_loadu_ps(child + offset) : _mm256_set1_ps(endpoint);
        if (derivative != 0.0f) {
            const __m256 distance = _mm256_sub_ps(_mm256_loadu_ps(coordinates + offset), _mm256_set1_ps(location));
            result = _mm256_add_ps(result, _mm256_mul_ps(_mm256_set1_ps(derivative), distance));
        }
        _mm256_storeu_ps(output + offset, result);
    }
}

#endif
