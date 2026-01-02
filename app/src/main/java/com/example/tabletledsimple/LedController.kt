package com.example.tabletledsimple

import android.util.Log
import com.example.elcapi.jnielc

object LedController {
    private const val TAG = "LedController"

    // Flags from the vendor's working sample:
    private const val FLAG_RED   = 0xA1
    private const val FLAG_GREEN = 0xA2
    private const val FLAG_BLUE  = 0xA3

    /** Convert 0..255 UI slider to driver range 0..15 */
    private fun to15(v: Int): Int = ((v.coerceIn(0, 255) * 15) + 127) / 255

    /** High-level: set RGB with optional brightness (all inputs 0..255). */
    fun applyRgbBrightness(r: Int, g: Int, b: Int, brightness: Int?) {
        val br15 = brightness?.let { to15(it) } ?: 15
        val r15 = to15(r) * br15 / 15
        val g15 = to15(g) * br15 / 15
        val b15 = to15(b) * br15 / 15

        Log.d(TAG, "apply r=$r g=$g b=$b br=$brightness -> R15=$r15 G15=$g15 B15=$b15")

        val s1 = jnielc.seekstart()
        Log.d(TAG, "seekstart() -> $s1")
        try {
            val rr = jnielc.ledseek(FLAG_RED,   r15)
            val gg = jnielc.ledseek(FLAG_GREEN, g15)
            val bb = jnielc.ledseek(FLAG_BLUE,  b15)
            Log.d(TAG, "ledseek(R=$r15)->$rr, (G=$g15)->$gg, (B=$b15)->$bb")
        } finally {
            val s2 = jnielc.seekstop()
            Log.d(TAG, "seekstop() -> $s2")
        }
    }

    /** Turn everything off (all 3 channels = 0). */
    fun off() {
        Log.d(TAG, "off()")
        val s1 = jnielc.seekstart()
        Log.d(TAG, "seekstart() -> $s1")
        try {
            val r0 = jnielc.ledseek(FLAG_RED,   0)
            val g0 = jnielc.ledseek(FLAG_GREEN, 0)
            val b0 = jnielc.ledseek(FLAG_BLUE,  0)
            Log.d(TAG, "ledseek(0) R->$r0 G->$g0 B->$b0")
        } finally {
            val s2 = jnielc.seekstop()
            Log.d(TAG, "seekstop() -> $s2")
        }
    }

    /** Raw helpers used by the probe buttons (use 0..15 directly). */
    fun setFlagLevel0to15(flag: Int, level0to15: Int) {
        val lv = level0to15.coerceIn(0, 15)
        Log.d(TAG, "raw 0..15 flag=0x${flag.toString(16)} level=$lv")
        val s1 = jnielc.seekstart()
        try {
            val rc = jnielc.ledseek(flag, lv)
            Log.d(TAG, "ledseek(flag=0x${flag.toString(16)}, lv=$lv) -> $rc")
        } finally {
            jnielc.seekstop()
        }
    }

    fun setFlagLevel255Scaled(flag: Int, level0to255: Int) {
        setFlagLevel0to15(flag, to15(level0to255))
    }

    fun setFlagLevelDirect(flag: Int, level0to255: Int) {
        // Driver expects 0..15; direct 0..255 is here only for experimentation.
        setFlagLevel0to15(flag, to15(level0to255))
    }
}
