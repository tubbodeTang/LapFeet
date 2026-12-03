/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 TapFeet Contributors
 */
package org.fcitx.fcitx5.android.input.candidates

import android.view.KeyEvent
import org.fcitx.fcitx5.android.core.Key
import org.fcitx.fcitx5.android.data.prefs.HardwareChord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for the Mod-Tap (ADR-0005) pure predicates in
 * [HardwareShortcutResolver]: the per-family chord-binding detector (the arm gate's
 * "does this modifier family even have chords" half) and the modifier-family
 * mapping. Prefs-backed wrappers (`isDualRoleBareKey`, `hasChordBindingForModifier`)
 * are exercised on-device; the logic core under test here is
 * [ChordFamily.bindingForFamily].
 */
class HardwareModTapTest {

    private fun key(sym: Int, states: Int = 0) = Key(sym, states, "", "")

    private fun binding(sym: Int, states: Int = 0): HardwareShortcutResolver.ParsedKey.Ref =
        HardwareShortcutResolver.ParsedKey.Ref(key(sym, states))

    private fun chord(modifier: String, innerSym: Int): HardwareShortcutResolver.ParsedKey.Chord =
        HardwareShortcutResolver.ParsedKey.Chord(modifier, binding(innerSym))

    private val symE = 'e'.code
    private val symQ = 'q'.code

    // ---------------------------------------------------------------- chord-binding gate

    @Test
    fun chordBindingOfFamilyIsConflict() {
        // Alt_R has a chord binding (Alt_R+e) -> Mod-Tap may arm on the Alt_R dual-role key.
        assertTrue(
            ChordFamily.bindingForFamily(
                HardwareChord.ALT_R,
                listOf(chord(HardwareChord.ALT_R, symE))
            )
        )
    }

    @Test
    fun chordOfDifferentFamilyIsNoConflict() {
        // The dual-role key is Alt_R; a Shift_L+e chord does not make Alt_R arm.
        assertFalse(
            ChordFamily.bindingForFamily(
                HardwareChord.ALT_R,
                listOf(chord(HardwareChord.SHIFT_L, symE))
            )
        )
    }

    @Test
    fun nonChordActionBindingIsNoConflict() {
        // A plain action binding (no modifier) can never be a chord half.
        assertFalse(
            ChordFamily.bindingForFamily(
                HardwareChord.ALT_R,
                listOf(binding(symE))
            )
        )
    }

    @Test
    fun pseudoModifierChordsAreTheirOwnFamily() {
        // Sym/Fn chords are governed by the existing tap-hold path, not Mod-Tap:
        // they must NOT arm an Alt/Shift dual-role key.
        assertFalse(
            ChordFamily.bindingForFamily(
                HardwareChord.ALT_R,
                listOf(chord(HardwareChord.SYM, symE), chord(HardwareChord.FN, symQ))
            )
        )
        assertTrue(
            ChordFamily.bindingForFamily(
                HardwareChord.SYM,
                listOf(chord(HardwareChord.SYM, symE))
            )
        )
    }

    @Test
    fun emptyBindingsAreNoConflict() {
        assertFalse(ChordFamily.bindingForFamily(HardwareChord.ALT_R, emptyList()))
    }

    // ---------------------------------------------------------------- family mapping

    @Test
    fun modifierFamilyMapping() {
        assertEquals(
            HardwareChord.ALT_R,
            ChordFamily.modifierFamilyForKeyCode(KeyEvent.KEYCODE_ALT_RIGHT)
        )
        assertEquals(
            HardwareChord.ALT_L,
            ChordFamily.modifierFamilyForKeyCode(KeyEvent.KEYCODE_ALT_LEFT)
        )
        assertEquals(
            HardwareChord.SHIFT_L,
            ChordFamily.modifierFamilyForKeyCode(KeyEvent.KEYCODE_SHIFT_LEFT)
        )
        assertEquals(
            HardwareChord.SHIFT_R,
            ChordFamily.modifierFamilyForKeyCode(KeyEvent.KEYCODE_SHIFT_RIGHT)
        )
        // 伪修饰键家族必须映射（spec G1 的「六个和弦修饰键」）：Sym 的两个 Android keyCode、
        // Fn 的 Titan 实测 403 与标准 KEYCODE_FUNCTION —— 单一数据源来自 HardwareSpecialKeys。
        assertEquals(HardwareChord.SYM, ChordFamily.modifierFamilyForKeyCode(KeyEvent.KEYCODE_SYM))
        assertEquals(
            HardwareChord.SYM,
            ChordFamily.modifierFamilyForKeyCode(KeyEvent.KEYCODE_PICTSYMBOLS)
        )
        assertEquals(HardwareChord.FN, ChordFamily.modifierFamilyForKeyCode(403))
        assertEquals(
            HardwareChord.FN,
            ChordFamily.modifierFamilyForKeyCode(KeyEvent.KEYCODE_FUNCTION)
        )
        // Letters and the CapsLock key have no chord family.
        assertNull(ChordFamily.modifierFamilyForKeyCode(KeyEvent.KEYCODE_E))
        assertNull(ChordFamily.modifierFamilyForKeyCode(KeyEvent.KEYCODE_CAPS_LOCK))
    }

    // ---------------------------------------------------------------- arm gate counts paging chords

    @Test
    fun pagingChordCountsAsFamilyBinding() {
        // Sym+O 形态的翻页和弦让 Sym 家族满足挂起门槛（ADR 决策 5：第二键表 = 动作 ∪ 翻页）。
        assertTrue(
            ChordFamily.bindingForFamily(
                HardwareChord.SYM,
                listOf(chord(HardwareChord.SYM, 'o'.code))
            )
        )
        // 但别家家族的翻页和弦不算（Alt_R 家族只有 Shift_L 翻页绑定时不挂起）。
        assertFalse(
            ChordFamily.bindingForFamily(
                HardwareChord.ALT_R,
                listOf(chord(HardwareChord.SHIFT_L, 'o'.code))
            )
        )
    }

    // ---------------------------------------------------------------- second-key decision (AC1/AC3 vs AC7)
    // 挂起期间第二键到达时，服务层问 resolveAction/resolvePaging 的就是这套匹配：
    // 快照里冻结的「修饰键按住」状态必须让和弦绑定命中、未绑定的字母不命中。

    private fun press(
        keyCode: Int,
        unicode: Int = 0,
        fn: Boolean = false,
        sym: Boolean = false,
    ) = KeyPress(keyCode, unicode, 0, 0, fn, sym)

    @Test
    fun heldSymMakesChordBindingMatchSecondKey() {
        // 按住 Sym 时按 x：Sym+x 动作绑定命中（第二键 = 已绑定和弦键 → 作废挂起，AC1）。
        val xp = press(KeyEvent.KEYCODE_X, sym = true)
        assertTrue(HardwareKeyMatcher.matchesParsedKey(xp, chord(HardwareChord.SYM, 'x'.code)))
        // 按住 Sym 时按 o：Sym+o 翻页绑定同样命中（AC3 走同一条匹配，服务层由 resolvePaging 问出）。
        val op = press(KeyEvent.KEYCODE_O, sym = true)
        assertTrue(HardwareKeyMatcher.matchesParsedKey(op, chord(HardwareChord.SYM, 'o'.code)))
    }

    @Test
    fun heldSymDoesNotMatchUnboundLetter() {
        // 按住 Sym 时按 o，但绑定的是 Sym+x：内层键不同 → 不命中（第二键 = 其它键 → 先补发选字，AC7）。
        val op = press(KeyEvent.KEYCODE_O, sym = true)
        assertFalse(HardwareKeyMatcher.matchesParsedKey(op, chord(HardwareChord.SYM, 'x'.code)))
    }

    @Test
    fun fnHeldMakesFnChordMatch() {
        // Fn 家族同理：按住 Fn 时按 e，Fn+e 绑定命中。
        val ep = press(KeyEvent.KEYCODE_E, fn = true)
        assertTrue(HardwareKeyMatcher.matchesParsedKey(ep, chord(HardwareChord.FN, 'e'.code)))
        // 未按 Fn 时同一键：不命中。
        assertFalse(
            HardwareKeyMatcher.matchesParsedKey(
                press(KeyEvent.KEYCODE_E), chord(HardwareChord.FN, 'e'.code)
            )
        )
    }

    @Test
    fun releasedModifierMatchesNothing() {
        // 修饰键已松手（按住状态未冻结进快照）→ 和弦绑定一律不命中。
        val xp = press(KeyEvent.KEYCODE_X)
        assertFalse(HardwareKeyMatcher.matchesParsedKey(xp, chord(HardwareChord.SYM, 'x'.code)))
        assertFalse(HardwareKeyMatcher.matchesParsedKey(xp, chord(HardwareChord.FN, 'x'.code)))
    }
}
