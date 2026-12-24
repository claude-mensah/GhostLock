package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.MotionSensitivity
import com.example.data.model.PointF
import com.example.data.model.SecurityConfig
import com.example.data.model.SecurityEvent
import com.example.data.model.EventType
import com.example.data.repository.SecurityRepository
import com.example.logic.GestureMatcher
import com.example.logic.MotionTamperMonitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuditV11Test {

  private fun lShape(offsetX: Float = 0f, offsetY: Float = 0f, mirror: Boolean = false): List<PointF> {
    val base = listOf(
      PointF(0.1f, 0.1f), PointF(0.1f, 0.5f), PointF(0.1f, 0.9f),
      PointF(0.5f, 0.9f), PointF(0.9f, 0.9f)
    )
    return base.map {
      val x = if (mirror) 1f - it.x else it.x
      PointF(x + offsetX, it.y + offsetY)
    }
  }

  @Test
  fun `gesture matcher is translation invariant and rejects mirror`() {
    val template = GestureMatcher.normalize(lShape())
    assertTrue(GestureMatcher.isMatch(lShape(offsetX = 0.4f, offsetY = -0.2f), template))
    assertFalse(GestureMatcher.isMatch(lShape(mirror = true), template))
  }

  @Test
  fun `gesture threshold is configurable`() {
    val template = GestureMatcher.normalize(lShape())
    val score = GestureMatcher.calculateMatchScore(lShape(), template)
    assertTrue(score >= 0.85f)
    assertTrue(GestureMatcher.isMatch(lShape(), template, threshold = 0.50f))
    assertFalse(GestureMatcher.isMatch(lShape(mirror = true), template, threshold = 0.50f))
  }

  @Test
  fun `weak pins are rejected everywhere`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val repo = SecurityRepository(context)
    assertFalse(SecurityConfig.isAcceptablePin("1234"))
    assertFalse(SecurityConfig.isAcceptablePin("0000"))
    assertFalse(repo.saveEmergencyPin("1234"))
    assertFalse(repo.verifyEmergencyPin("1234"))
    assertTrue(repo.saveEmergencyPin("749281"))
    assertTrue(repo.verifyEmergencyPin("749281"))
  }

  @Test
  fun `config is stored encrypted with no plaintext strategy keys`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val repo = SecurityRepository(context)
    repo.updateConfig(
      SecurityConfig(
        savedTapCount = 7,
        gestureMatchThreshold = 0.75f,
        requirePinAfterGesture = true,
        onboardingCompleted = true
      )
    )
    val prefs = context.getSharedPreferences("ghostlock_prefs", Context.MODE_PRIVATE)
    assertTrue(prefs.getString("config_encrypted_v2", null)?.startsWith("v1:") == true)
    assertFalse(prefs.contains("unlock_type"))
    assertFalse(prefs.contains("tap_count"))
    assertFalse(prefs.contains("decoy_mode"))
    assertFalse(prefs.contains("quadrant_combo"))
    val reloaded = SecurityRepository(context).configFlow.value
    assertEquals(7, reloaded.savedTapCount)
    assertEquals(0.75f, reloaded.gestureMatchThreshold, 0.001f)
    assertTrue(reloaded.requirePinAfterGesture)
  }

  @Test
  fun `event ids are unique within the same millisecond`() {
    val ids = (1..1000).map { SecurityEvent(eventType = EventType.ARMED).id }
    assertEquals(ids.size, ids.toSet().size)
  }

  @Test
  fun `motion raw fallback needs a higher threshold`() {
    val mag = MotionSensitivity.MEDIUM.thresholdMs2 * 1.05f
    assertTrue(MotionTamperMonitor.exceedsThreshold(mag, MotionSensitivity.MEDIUM, rawFallback = false))
    assertFalse(MotionTamperMonitor.exceedsThreshold(mag, MotionSensitivity.MEDIUM, rawFallback = true))
  }

  @Test
  fun `encrypted journal export is opaque`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val repo = SecurityRepository(context)
    repo.logEvent(EventType.ARMED)
    val exported = repo.exportEncryptedEvents()
    assertTrue(exported.startsWith("v1:"))
    assertFalse(exported.contains("ARMED"))
  }
}
