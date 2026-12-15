package com.example.findme.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class GroupPlanPoll(
    val id: String,
    @SerialName("owner_id") val ownerId: String,
    @SerialName("owner_name") val ownerName: String,
    val title: String,
    val options: List<GroupPlanOption>
)

@Serializable
data class GroupPlanOption(
    val number: Int,
    @SerialName("starts_at") val startsAt: String,
    @SerialName("ends_at") val endsAt: String,
    val votes: Int,
    val selected: Boolean
)
