package com.savewave.app.time

/** Deterministic time source seam for :core components and tests. */
fun interface Clock {
    fun nowMs(): Long

    companion object {
        val System: Clock = Clock { java.lang.System.currentTimeMillis() }
    }
}
