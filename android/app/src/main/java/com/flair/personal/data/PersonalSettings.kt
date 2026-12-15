package com.flair.personal.data

import android.content.Context
import androidx.core.content.edit
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.flair.personal.ModelProtocol
import com.flair.personal.ProviderForm
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

internal class PersonalSettings(context: Context) {
    private val prefs = context.getSharedPreferences("flair_settings", Context.MODE_PRIVATE)
    private val secrets = context.getSharedPreferences("flair_secrets", Context.MODE_PRIVATE)
    private val credentials = CredentialStore()

    var avatarId: Int?
        get() = prefs.getInt("avatar", 0).takeIf { it in 1..18 }
        set(value) { prefs.edit { putInt("avatar", value ?: 0) } }

    var customAvatar: String?
        get() = prefs.getString("custom_avatar", null)
        set(value) { prefs.edit { putString("custom_avatar", value) } }

    var profileName: String
        get() = prefs.getString("profile_name", "").orEmpty()
        set(value) { prefs.edit { putString("profile_name", value) } }

    val onboardingComplete: Boolean get() = prefs.getBoolean("onboarding_complete", false)

    fun completeOnboarding(name: String) {
        prefs.edit {
            putString("profile_name", name)
            putBoolean("onboarding_complete", true)
            if (avatarId == null && customAvatar == null) putInt("avatar", 1)
        }
    }

    var glassStyle: String
        get() = prefs.getString("glass_style", "LIQUID") ?: "LIQUID"
        set(value) { prefs.edit { putString("glass_style", value) } }

    var workspaceUri: String?
        get() = prefs.getString("workspace_uri", null)
        set(value) { prefs.edit { putString("workspace_uri", value) } }

    var officeDiagnostic: String?
        get() = prefs.getString("office_diagnostic", null)
        set(value) { prefs.edit { putString("office_diagnostic", value) } }

    var nightGlow: Boolean
        get() = prefs.getBoolean("night_glow", true)
        set(value) { prefs.edit { putBoolean("night_glow", value) } }

    var appearanceMode: String
        get() = prefs.getString("appearance_mode", "SYSTEM") ?: "SYSTEM"
        set(value) { prefs.edit { putString("appearance_mode", value) } }

    var pageShimmer: Boolean
        get() = prefs.getBoolean("page_shimmer", false)
        set(value) { prefs.edit { putBoolean("page_shimmer", value) } }

    var defaultCalendarId: Long?
        get() = prefs.getLong("calendar", -1).takeIf { it >= 0 }
        set(value) { prefs.edit { putLong("calendar", value ?: -1) } }

    var conversationId: String
        get() = prefs.getString("conversation", null) ?: UUID.randomUUID().toString().also { conversationId = it }
        set(value) { prefs.edit { putString("conversation", value) } }

    var selectedProviderId: String?
        get() = prefs.getString("provider", null)
        set(value) { prefs.edit { putString("provider", value) } }

    fun providers(): List<ProviderForm> {
        val rows = JSONArray(prefs.getString("providers", "[]") ?: "[]")
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val id = row.getString("id")
            ProviderForm(
                id, row.getString("name"), row.getString("url"), row.getString("model"),
                ModelProtocol.valueOf(row.getString("protocol")), secrets.contains(id),
                row.optBoolean("toolCalls", true), row.optString("presetId").takeIf { it.isNotBlank() }
            )
        }
    }

    @Synchronized
    fun saveProvider(provider: ProviderForm, apiKey: String): String {
        val current = providers()
        val id = provider.id.ifBlank { UUID.randomUUID().toString() }
        require(provider.id.isBlank() || current.any { it.id == id }) { "模型配置不存在。" }
        val old = current.firstOrNull { it.id == id }
        val sameEndpoint = old?.sameEndpoint(provider.baseUrl, provider.protocol.name) == true
        require(apiKey.isNotBlank() || (sameEndpoint && secrets.contains(id))) {
            "请输入此服务地址对应的 API Key。"
        }
        val copy = provider.copy(id = id)
        if (apiKey.isNotBlank()) {
            val encrypted = "v2:" + credentials.encrypt(copy.secretContext(), apiKey)
            check(secrets.edit().putString(id, encrypted).commit()) { "无法保存 API Key。" }
        }
        val updated = if (provider.id.isBlank()) current + copy else current.map { if (it.id == id) copy else it }
        writeProviders(updated, id)
        return id
    }

    @Synchronized
    fun removeProvider(id: String) {
        val updated = providers().filterNot { it.id == id }
        val active = selectedProviderId?.takeIf { it != id } ?: updated.firstOrNull()?.id
        writeProviders(updated, active)
        check(secrets.edit().remove(id).commit()) { "无法清除模型密钥。" }
    }

    @Synchronized
    fun readKey(provider: ProviderForm): String {
        val current = providers().singleOrNull { it.id == provider.id }
        check(current?.sameEndpoint(provider.baseUrl, provider.protocol.name) == true) {
            "模型连接已更改，请重新选择连接。"
        }
        val encrypted = secrets.getString(provider.id, null) ?: error("请在设置中填写 API Key。")
        return try {
            if (encrypted.startsWith("v2:")) credentials.decrypt(provider.secretContext(), encrypted.removePrefix("v2:"))
            else credentials.decrypt(provider.id, encrypted) // Existing keys remain readable after upgrade.
        } catch (_: java.security.GeneralSecurityException) {
            error("无法读取本机密钥，请在设置中重新填写 API Key。")
        } catch (_: IllegalArgumentException) {
            error("本机密钥格式无效，请在设置中重新填写 API Key。")
        }
    }

    private fun writeProviders(providers: List<ProviderForm>, selected: String?) {
        val array = JSONArray()
        providers.forEach { provider ->
            array.put(JSONObject()
                .put("id", provider.id)
                .put("name", provider.name)
                .put("url", provider.baseUrl)
                .put("model", provider.model)
                .put("protocol", provider.protocol.name)
                .put("toolCalls", provider.toolCalls)
                .put("presetId", provider.presetId))
        }
        check(prefs.edit().putString("providers", array.toString()).putString("provider", selected).commit()) {
            "无法保存模型设置。"
        }
    }
}

internal class CredentialStore(private val alias: String = "flair.model-settings") {

    fun encrypt(profileId: String, value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(profileId.toByteArray())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), Base64.NO_WRAP)
    }

    fun decrypt(profileId: String, encrypted: String): String {
        val bytes = Base64.decode(encrypted, Base64.NO_WRAP)
        require(bytes.size > 12 + 16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD(profileId.toByteArray())
        return cipher.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        return generator.generateKey()
    }
}
