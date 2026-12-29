package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

sealed interface UiState<out T> {
  data object Loading : UiState<Nothing>
  data class Success<T>(val data: T) : UiState<T>
  data class Error(val message: String) : UiState<Nothing>
}

@Keep
@IgnoreExtraProperties
data class RemoteDevice(
  @DocumentId val id: String = "",
  val userId: String = "",
  val deviceName: String = "",
  val pairingCode: String = "",
  val kdfSalt: String = "",
  val authVerifier: String = "",
  val online: Boolean = false,
  val screenOn: Boolean = true,
  val projectionActive: Boolean = false,
  val accessibilityActive: Boolean = false,
  val screenWidth: Long = 0L,
  val screenHeight: Long = 0L,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class RemoteCommandDoc(
  @DocumentId val id: String = "",
  val userId: String = "",
  val iv: String = "",
  val payload: String = "",
  val status: String = "pending",
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

data class DecryptedCommand(
  val type: String,
  val x: Float = 0f,
  val y: Float = 0f,
  val x2: Float = 0f,
  val y2: Float = 0f,
  val durationMs: Long = 60L,
  val text: String = "",
  val ts: Long = 0L,
  val nonce: String = "",
)
