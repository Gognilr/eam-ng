package com.plant.eam.app.signature

data class InkPolicy(
    val minStrokes: Int,
    val minWidthFraction: Float,
    val minPoints: Int,
) {
    init {
        require(minStrokes > 0 && minPoints > 0)
        require(minWidthFraction in 0f..1f)
    }
}

data class InkStroke(
    val pointerId: Int,
    val normalizedWidth: Float,
    val pointCount: Int,
)

class SignatureInputPolicy(
    private val policy: InkPolicy,
) {
    fun isValid(strokes: List<InkStroke>): Boolean =
        strokes.size >= policy.minStrokes &&
            strokes.sumOf(InkStroke::pointCount) >= policy.minPoints &&
            strokes.maxOfOrNull(InkStroke::normalizedWidth)?.let { it >= policy.minWidthFraction } == true

    fun acceptedPointerIds(pointerIds: List<Int>): List<Int> = pointerIds.take(1)
}
