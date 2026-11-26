package com.prism.core

import com.prism.launcher.platform.FloatStore

/**
 * A test brain's stores are always on the heap (only the app sets AetherStore's placement): the
 * live array behind one, so a test can fill, compare and alias it as it did when it was a FloatArray.
 */
internal val FloatStore.arr: FloatArray
    get() = heapArrayOrNull() ?: error("a test brain's stores live on the heap")
