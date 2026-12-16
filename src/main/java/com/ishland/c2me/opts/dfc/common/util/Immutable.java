package com.ishland.c2me.opts.dfc.common.util;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/// Marks a value whose contents must remain unchanged through every reference
/// once it is passed to or exposed by the annotated API. This contract is
/// enforced by convention. Copy the value first if another owner may modify it.
///
/// For arrays, place the annotation on the array dimension, as in
/// `float @Immutable [] values`. No caller may write to its elements.
@Documented
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.TYPE_USE)
public @interface Immutable {
}
