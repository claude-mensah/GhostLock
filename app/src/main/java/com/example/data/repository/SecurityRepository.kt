package com.example.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.example.data.model.AppIconAlias
import com.example.data.model.DecoyMode
import com.example.data.model.EventDetailCode
import com.example.data.model.EventType
import com.example.data.model.FailsafeCorner
import com.example.data.model.MotionSensitivity
import com.example.data.model.PointF
import com.example.data.model.SecurityConfig
import com.example.data.model.SecurityEvent
import com.example.data.model.UnlockType
import com.example.data.security.CryptoVault
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

class SecurityRepository(
  context: Context,
  private val cryptoVault: CryptoVault = CryptoVault()
) {
  private val prefs: SharedPreferences =
    context.getSharedPreferences("ghostlock_prefs", Context.MODE_PRIVATE)

  private val _configFlow = MutableStateFlow(loadConfig())
  val configFlow: StateFlow<SecurityConfig> = _configFlow.asStateFlow()

  private val _eventsFlow = MutableStateFlow(loadEvents())
  val eventsFlow: StateFlow<List<SecurityEvent>> = _eventsFlow.asStateFlow()

  private fun loadConfig(): SecurityConfig {
    // Encrypted whole-config blob (audit v1.1): no plaintext strategy fields at rest.
    prefs.getString(KEY_CONFIG_ENCRYPTED, null)?.let { blob ->
      cryptoVault.decrypt(blob)?.let { json ->
        runCatching { return configFromJson(JSONObject(json)) }
      }
    }
    val legacy = loadLegacyConfig()
    // Migrate legacy plaintext fields into the encrypted blob, then erase them.
    persistEncryptedConfig(legacy)
    prefs.edit().apply { LEGACY_PLAINTEXT_KEYS.forEach { remove(it) }; apply() }
    return legacy
  }

  private fun loadLegacyConfig(): SecurityConfig {
    // Migrate legacy plaintext backup_pin if present
    val legacyPin = prefs.getString("backup_pin", null)
    val existingHash = prefs.getString("pin_hash", null)
    val existingSalt = prefs.getString("pin_salt", null)

    var pinLength = prefs.getInt("pin_length", 4)
    var isCustomPin = prefs.getBoolean("is_custom_pin", false)

    if (existingHash == null || existingSalt == null) {
      val seedPin = legacyPin ?: SecurityConfig.DEFAULT_LEGACY_PIN
      val (hash, salt) = cryptoVault.hashPin(seedPin)
      pinLength = seedPin.length
      isCustomPin = legacyPin != null && legacyPin != SecurityConfig.DEFAULT_LEGACY_PIN
      prefs.edit()
        .putString("pin_hash", hash)
        .putString("pin_salt", salt)
        .putInt("pin_length", pinLength)
        .putBoolean("is_custom_pin", isCustomPin)
        .remove("backup_pin")
        .apply()
    } else if (legacyPin != null) {
      prefs.edit().remove("backup_pin").apply()
    }

    val unlockTypeName = prefs.getString("unlock_type", UnlockType.SYMBOL.name) ?: UnlockType.SYMBOL.name
    val unlockType = runCatching { UnlockType.valueOf(unlockTypeName) }.getOrDefault(UnlockType.SYMBOL)

    val cornerName = prefs.getString("failsafe_corner", FailsafeCorner.TOP_RIGHT.name) ?: FailsafeCorner.TOP_RIGHT.name
    val corner = runCatching { FailsafeCorner.valueOf(cornerName) }.getOrDefault(FailsafeCorner.TOP_RIGHT)

    val decoyModeName = prefs.getString("decoy_mode", DecoyMode.PITCH_BLACK.name) ?: DecoyMode.PITCH_BLACK.name
    val decoyMode = runCatching { DecoyMode.valueOf(decoyModeName) }.getOrDefault(DecoyMode.PITCH_BLACK)

    val sensitivityName = prefs.getString("motion_sensitivity", MotionSensitivity.MEDIUM.name) ?: MotionSensitivity.MEDIUM.name
    val motionSensitivity = runCatching { MotionSensitivity.valueOf(sensitivityName) }.getOrDefault(MotionSensitivity.MEDIUM)

    val aliasName = prefs.getString("app_icon_alias", AppIconAlias.GHOSTLOCK.name) ?: AppIconAlias.GHOSTLOCK.name
    val appIconAlias = runCatching { AppIconAlias.valueOf(aliasName) }.getOrDefault(AppIconAlias.GHOSTLOCK)

    val tapCount = prefs.getInt("tap_count", 4)
    val fakeShutdown = prefs.getBoolean("fake_shutdown", true)
    val vibrate = prefs.getBoolean("vibrate_on_success", true)
    val dimBrightness = prefs.getBoolean("dim_brightness", true)
    val armDelay = prefs.getInt("arm_delay", 3)

    // Load encrypted Quadrant Combo (with transparent legacy migration)
    val rawCombo = prefs.getString("quadrant_combo", null)
    val decryptedComboStr = cryptoVault.decrypt(rawCombo) ?: "1,2,4,3"
    if (rawCombo != null && !rawCombo.startsWith("v1:")) {
      prefs.edit().putString("quadrant_combo", cryptoVault.encrypt(decryptedComboStr)).apply()
    }
    val combo = decryptedComboStr.split(",")
      .mapNotNull { it.trim().toIntOrNull() }
      .ifEmpty { listOf(1, 2, 4, 3) }

    // Load encrypted Symbol Points (with transparent legacy migration)
    val rawPoints = prefs.getString("symbol_points", null)
    val decryptedPointsJson = cryptoVault.decrypt(rawPoints)
    if (rawPoints != null && !rawPoints.startsWith("v1:") && decryptedPointsJson != null) {
      prefs.edit().putString("symbol_points", cryptoVault.encrypt(decryptedPointsJson)).apply()
    }
    val symbolPoints = if (decryptedPointsJson != null) {
      parsePoints(decryptedPointsJson)
    } else {
      SecurityConfig.defaultSymbolPoints()
    }

    val enableLockTask = prefs.getBoolean("enable_lock_task", true)
    val autoReopen = prefs.getBoolean("auto_reopen_on_home", true)
    val showDeadBattery = prefs.getBoolean("show_dead_battery_on_tamper", true)
    val enableMotionDetection = prefs.getBoolean("enable_motion_detection", false)
    val onboardingCompleted = prefs.getBoolean("onboarding_completed", false)
    val selectedLanguage = prefs.getString("selected_language_tag", "") ?: ""
    val enableUpdateCheck = prefs.getBoolean("enable_update_check", true)
    val dismissedReleaseTag = prefs.getString("dismissed_release_tag", "") ?: ""
    val lastUpdateCheckMs = prefs.getLong("last_update_check_ms", 0L)

    return SecurityConfig(
      activeUnlockType = unlockType,
      savedSymbolPoints = symbolPoints,
      savedTapCount = tapCount,
      savedQuadrantCombo = combo,
      pinLength = pinLength,
      isCustomPinConfigured = isCustomPin,
      failsafeCorner = corner,
      decoyMode = decoyMode,
      enableFakeShutdown = fakeShutdown,
      vibrateOnSuccess = vibrate,
      dimBrightnessToMin = dimBrightness,
      armDelaySeconds = armDelay,
      enableLockTask = enableLockTask,
      autoReopenOnHome = autoReopen,
      showDeadBatteryOnTamper = showDeadBattery,
      enableMotionDetection = enableMotionDetection,
      motionSensitivity = motionSensitivity,
      appIconAlias = appIconAlias,
      onboardingCompleted = onboardingCompleted,
      selectedLanguageTag = selectedLanguage,
      enableUpdateCheck = enableUpdateCheck,
      dismissedReleaseTag = dismissedReleaseTag,
      lastUpdateCheckMs = lastUpdateCheckMs
    )
  }

  fun updateConfig(config: SecurityConfig) {
    _configFlow.value = config
    persistEncryptedConfig(config)
    prefs.edit().apply { LEGACY_PLAINTEXT_KEYS.forEach { remove(it) }; apply() }
  }

  private fun persistEncryptedConfig(config: SecurityConfig) {
    prefs.edit()
      .putString(KEY_CONFIG_ENCRYPTED, cryptoVault.encrypt(configToJson(config).toString()))
      .apply()
  }

  private fun configToJson(c: SecurityConfig): JSONObject = JSONObject().apply {
    put("unlock_type", c.activeUnlockType.name)
    put("symbol_points", JSONArray(serializePoints(c.savedSymbolPoints)))
    put("tap_count", c.savedTapCount)
    put("quadrant_combo", c.savedQuadrantCombo.joinToString(","))
    put("pin_length", c.pinLength)
    put("is_custom_pin", c.isCustomPinConfigured)
    put("failsafe_corner", c.failsafeCorner.name)
    put("decoy_mode", c.decoyMode.name)
    put("fake_shutdown", c.enableFakeShutdown)
    put("vibrate_on_success", c.vibrateOnSuccess)
    put("dim_brightness", c.dimBrightnessToMin)
    put("arm_delay", c.armDelaySeconds)
    put("enable_lock_task", c.enableLockTask)
    put("auto_reopen_on_home", c.autoReopenOnHome)
    put("show_dead_battery_on_tamper", c.showDeadBatteryOnTamper)
    put("enable_motion_detection", c.enableMotionDetection)
    put("motion_sensitivity", c.motionSensitivity.name)
    put("app_icon_alias", c.appIconAlias.name)
    put("onboarding_completed", c.onboardingCompleted)
    put("selected_language_tag", c.selectedLanguageTag)
    put("enable_update_check", c.enableUpdateCheck)
    put("dismissed_release_tag", c.dismissedReleaseTag)
    put("last_update_check_ms", c.lastUpdateCheckMs)
    put("gesture_threshold", c.gestureMatchThreshold.toDouble())
    put("require_pin_after_gesture", c.requirePinAfterGesture)
  }

  private fun configFromJson(o: JSONObject): SecurityConfig {
    fun <T : Enum<T>> enumOr(name: String, values: Array<T>, fallback: T): T =
      values.firstOrNull { it.name == o.optString(name) } ?: fallback
    val combo = o.optString("quadrant_combo", "1,2,4,3").split(",")
      .mapNotNull { it.trim().toIntOrNull() }.ifEmpty { listOf(1, 2, 4, 3) }
    val points = o.optJSONArray("symbol_points")?.let { parsePoints(it.toString()) }
      ?: SecurityConfig.defaultSymbolPoints()
    return SecurityConfig(
      activeUnlockType = enumOr("unlock_type", UnlockType.values(), UnlockType.SYMBOL),
      savedSymbolPoints = points,
      savedTapCount = o.optInt("tap_count", 4),
      savedQuadrantCombo = combo,
      pinLength = o.optInt("pin_length", 4),
      isCustomPinConfigured = o.optBoolean("is_custom_pin", false),
      failsafeCorner = enumOr("failsafe_corner", FailsafeCorner.values(), FailsafeCorner.TOP_RIGHT),
      decoyMode = enumOr("decoy_mode", DecoyMode.values(), DecoyMode.PITCH_BLACK),
      enableFakeShutdown = o.optBoolean("fake_shutdown", true),
      vibrateOnSuccess = o.optBoolean("vibrate_on_success", true),
      dimBrightnessToMin = o.optBoolean("dim_brightness", true),
      armDelaySeconds = o.optInt("arm_delay", 3),
      enableLockTask = o.optBoolean("enable_lock_task", true),
      autoReopenOnHome = o.optBoolean("auto_reopen_on_home", true),
      showDeadBatteryOnTamper = o.optBoolean("show_dead_battery_on_tamper", true),
      enableMotionDetection = o.optBoolean("enable_motion_detection", false),
      motionSensitivity = enumOr("motion_sensitivity", MotionSensitivity.values(), MotionSensitivity.MEDIUM),
      appIconAlias = enumOr("app_icon_alias", AppIconAlias.values(), AppIconAlias.GHOSTLOCK),
      onboardingCompleted = o.optBoolean("onboarding_completed", false),
      selectedLanguageTag = o.optString("selected_language_tag", ""),
      enableUpdateCheck = o.optBoolean("enable_update_check", true),
      dismissedReleaseTag = o.optString("dismissed_release_tag", ""),
      lastUpdateCheckMs = o.optLong("last_update_check_ms", 0L),
      gestureMatchThreshold = o.optDouble("gesture_threshold", 0.65)
        .toFloat().coerceIn(0.50f, 0.90f),
      requirePinAfterGesture = o.optBoolean("require_pin_after_gesture", false)
    )
  }

  /** Returns false and changes nothing for weak/default PINs (blocked everywhere). */
  fun saveEmergencyPin(pin: String): Boolean {
    if (!SecurityConfig.isAcceptablePin(pin)) return false
    val (hash, salt) = cryptoVault.hashPin(pin)
    val isCustom = true
    prefs.edit()
      .putString("pin_hash", hash)
      .putString("pin_salt", salt)
      .remove("backup_pin")
      .apply()
    val updated = _configFlow.value.copy(
      pinLength = pin.length,
      isCustomPinConfigured = isCustom
    )
    _configFlow.value = updated
    persistEncryptedConfig(updated)
    return true
  }

  fun verifyEmergencyPin(pin: String): Boolean {
    if (pin == SecurityConfig.DEFAULT_LEGACY_PIN) return false
    val hash = prefs.getString("pin_hash", null) ?: return false
    val salt = prefs.getString("pin_salt", null) ?: return false
    return cryptoVault.verifyPin(pin, hash, salt)
  }

  fun getPinFailedAttempts(): Int = prefs.getInt("pin_failed_attempts", 0)

  fun getPinLockoutUntilMs(): Long = prefs.getLong("pin_lockout_until_ms", 0L)

  fun recordPinFailure(nowMs: Long = System.currentTimeMillis()): Pair<Int, Long> {
    val attempts = getPinFailedAttempts() + 1
    val duration = CryptoVault.calculateLockoutDurationMs(attempts)
    val lockoutUntil = if (duration > 0L) nowMs + duration else 0L
    prefs.edit()
      .putInt("pin_failed_attempts", attempts)
      .putLong("pin_lockout_until_ms", lockoutUntil)
      .apply()
    return attempts to lockoutUntil
  }

  fun resetPinFailures() {
    prefs.edit()
      .putInt("pin_failed_attempts", 0)
      .putLong("pin_lockout_until_ms", 0L)
      .apply()
  }

  private fun parsePoints(json: String): List<PointF> {
    return runCatching {
      val array = JSONArray(json)
      val list = mutableListOf<PointF>()
      for (i in 0 until array.length()) {
        val obj = array.getJSONObject(i)
        list.add(PointF(obj.getDouble("x").toFloat(), obj.getDouble("y").toFloat()))
      }
      if (list.size >= 2) list else SecurityConfig.defaultSymbolPoints()
    }.getOrDefault(SecurityConfig.defaultSymbolPoints())
  }

  private fun serializePoints(points: List<PointF>): String {
    val array = JSONArray()
    for (pt in points) {
      val obj = JSONObject()
      obj.put("x", pt.x.toDouble())
      obj.put("y", pt.y.toDouble())
      array.put(obj)
    }
    return array.toString()
  }

  fun logEvent(
    type: EventType,
    details: String = "",
    detailCode: EventDetailCode = EventDetailCode.NONE,
    detailArg: String = ""
  ) {
    val newEvent = SecurityEvent(
      eventType = type,
      details = details,
      detailCode = detailCode,
      detailArg = detailArg
    )
    val current = _eventsFlow.value.toMutableList()
    current.add(0, newEvent)
    val trimmed = current.take(30)
    _eventsFlow.value = trimmed
    saveEvents(trimmed)
  }

  /** Encrypted (AES-256-GCM, device key) journal export payload for share intents. */
  fun exportEncryptedEvents(): String =
    prefs.getString("security_events", null) ?: cryptoVault.encrypt("[]")

  fun clearLogs() {
    _eventsFlow.value = emptyList()
    prefs.edit().remove("security_events").apply()
  }

  private fun saveEvents(events: List<SecurityEvent>) {
    val array = JSONArray()
    for (ev in events) {
      val obj = JSONObject()
      obj.put("id", ev.id)
      obj.put("timestamp", ev.timestamp)
      obj.put("type", ev.eventType.name)
      obj.put("details", ev.details)
      obj.put("code", ev.detailCode.name)
      obj.put("arg", ev.detailArg)
      array.put(obj)
    }
    val encrypted = cryptoVault.encrypt(array.toString())
    prefs.edit().putString("security_events", encrypted).apply()
  }

  private fun loadEvents(): List<SecurityEvent> {
    val raw = prefs.getString("security_events", null) ?: return emptyList()
    val json = cryptoVault.decrypt(raw) ?: return emptyList()
    if (!raw.startsWith("v1:")) {
      prefs.edit().putString("security_events", cryptoVault.encrypt(json)).apply()
    }
    return runCatching {
      val array = JSONArray(json)
      val list = mutableListOf<SecurityEvent>()
      for (i in 0 until array.length()) {
        val obj = array.getJSONObject(i)
        val type = runCatching { EventType.valueOf(obj.getString("type")) }.getOrDefault(EventType.FAILED_ATTEMPT)
        val code = runCatching {
          EventDetailCode.valueOf(obj.optString("code", EventDetailCode.NONE.name))
        }.getOrDefault(EventDetailCode.NONE)
        list.add(
          SecurityEvent(
            id = obj.getLong("id"),
            timestamp = obj.getLong("timestamp"),
            eventType = type,
            details = obj.optString("details", ""),
            detailCode = code,
            detailArg = obj.optString("arg", "")
          )
        )
      }
      list
    }.getOrDefault(emptyList())
  }

  companion object {
    private const val KEY_CONFIG_ENCRYPTED = "config_encrypted_v2"
    private val LEGACY_PLAINTEXT_KEYS = listOf(
      "unlock_type", "failsafe_corner", "decoy_mode", "tap_count", "pin_length",
      "is_custom_pin", "fake_shutdown", "vibrate_on_success", "dim_brightness",
      "arm_delay", "enable_lock_task", "auto_reopen_on_home",
      "show_dead_battery_on_tamper", "enable_motion_detection", "motion_sensitivity",
      "app_icon_alias", "onboarding_completed", "selected_language_tag",
      "enable_update_check", "github_repo_slug", "dismissed_release_tag",
      "last_update_check_ms", "quadrant_combo", "symbol_points", "backup_pin"
    )
  }
}
