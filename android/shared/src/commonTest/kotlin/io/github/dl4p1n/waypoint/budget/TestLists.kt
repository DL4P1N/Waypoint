package io.github.dl4p1n.waypoint.budget

/** java.util.List.replaceAll, which common Kotlin lacks: each item replaced by what [transform] makes of it. */
internal fun <T> MutableList<T>.replaceEach(transform: (T) -> T) {
  for (index in indices) this[index] = transform(this[index])
}
