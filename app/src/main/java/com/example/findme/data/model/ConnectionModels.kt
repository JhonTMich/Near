package com.example.findme.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AccountProfile(
    val id: String,
    @SerialName("display_name") val displayName: String,
    val timezone: String = "America/Lima",
    val username: String? = null
) {
    val needsProfile: Boolean get() = needsName || username.isNullOrBlank()

    // Compatibility with profiles created before the name onboarding existed.
    val needsName: Boolean get() = displayName.isBlank() || displayName.trim().equals("Mi cuenta", ignoreCase = true)
}

@Serializable
data class ConnectionVisibility(
    @SerialName("person_id") val personId: String,
    @SerialName("shares_schedule") val sharesSchedule: Boolean,
    @SerialName("shares_status") val sharesStatus: Boolean
)

@Serializable
data class PersonConnection(
    val id: String,
    @SerialName("person_a") val personA: String,
    @SerialName("person_b") val personB: String
) {
    fun otherPerson(userId: String) = if (personA == userId) personB else personA
}

@Serializable
data class ConnectionInvitation(
    @SerialName("owner_id") val ownerId: String,
    val code: String,
    @SerialName("expires_at") val expiresAt: String
)

@Serializable
data class QuickMessage(
    val id: String,
    @SerialName("user_id") val userId: String,
    val label: String,
    val message: String
)

@Serializable
data class ConnectionSignal(
    val id: String,
    @SerialName("sender_id") val senderId: String,
    @SerialName("recipient_id") val recipientId: String,
    val message: String,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("read_at") val readAt: String? = null
)

/** One person's private choices about one connection. A missing row means these defaults. */
@Serializable
data class ConnectionPreference(
    @SerialName("connection_id") val connectionId: String,
    @SerialName("owner_id") val ownerId: String,
    val nickname: String? = null,
    @SerialName("share_schedule") val shareSchedule: Boolean = true,
    @SerialName("share_status") val shareStatus: Boolean = true,
    val muted: Boolean = false,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault
    @SerialName("availability_only") val availabilityOnly: Boolean = false
)
