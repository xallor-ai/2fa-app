package com.xallor.app

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

class EntryAuthenticationGateTest {
 @Test fun `post resume without top ownership retains the pending authentication`() {
  val gate=EntryAuthenticationGate()
  assertFalse(gate.take(true,false));assertFalse(gate.take(true,false))
  assertTrue(gate.take(true,true));assertFalse(gate.take(true,true))
 }
 @Test fun `top ownership must not start before resumed lifecycle`() {
  val gate=EntryAuthenticationGate();assertFalse(gate.take(false,true));assertTrue(gate.take(true,true))
 }
 @Test fun `prompt ownership transitions cannot cause duplicate authentication`() {
  val gate=EntryAuthenticationGate();assertTrue(gate.take(true,true))
  assertFalse(gate.take(true,false));assertFalse(gate.take(true,true))
 }
 @Test fun `leaving rearms but must wait for the next foreground ownership`() {
  val gate=EntryAuthenticationGate();assertTrue(gate.take(true,true));gate.request()
  assertFalse(gate.take(false,false));assertFalse(gate.take(true,false))
  assertTrue(gate.take(true,true));assertFalse(gate.take(true,true))
 }
}
