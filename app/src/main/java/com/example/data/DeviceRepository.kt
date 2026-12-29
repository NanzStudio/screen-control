package com.example.data

import android.content.Context
import android.os.Build
import com.example.R
import com.example.security.StoredCredentialConfig
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class DeviceRepository(private val db: FirebaseFirestore) {

  constructor(
    context: Context
  ) : this(
    FirebaseFirestore.getInstance(
      context.applicationContext.getString(R.string.firestore_database_id)
    )
  )

  private val auth = Firebase.auth

  private fun requireUserId(): String {
    return auth.currentUser?.uid
      ?: throw IllegalStateException("Pengguna harus masuk dengan Google terlebih dahulu.")
  }

  fun observeDevice(deviceId: String): Flow<RemoteDevice?> = flow {
    val uid = requireUserId()
    val path = "users/$uid/devices/$deviceId"
    emitAll(
      db.collection("users")
        .document(uid)
        .collection("devices")
        .document(deviceId)
        .snapshots()
        .map { snapshot ->
          if (snapshot.exists()) {
            snapshot.toObject(
              RemoteDevice::class.java,
              DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
          } else {
            null
          }
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.GET, path)
          }
          throw error
        }
    )
  }

  fun observePendingCommands(deviceId: String): Flow<List<RemoteCommandDoc>> = flow {
    val uid = requireUserId()
    val path = "users/$uid/devices/$deviceId/commands"
    emitAll(
      db.collection("users")
        .document(uid)
        .collection("devices")
        .document(deviceId)
        .collection("commands")
        .whereEqualTo("status", "pending")
        .snapshots()
        .map { snapshot ->
          snapshot.toObjects(
            RemoteCommandDoc::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
          )
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  suspend fun registerOrUpdateCredentials(
    config: StoredCredentialConfig,
    online: Boolean,
    screenOn: Boolean,
    projectionActive: Boolean,
    accessibilityActive: Boolean,
    screenWidth: Int,
    screenHeight: Int,
  ): Result<Unit> {
    var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/devices/${config.deviceId}"
    return try {
      val uid = requireUserId()
      require(config.deviceId.isNotBlank()) { "ID perangkat tidak boleh kosong" }
      require(config.kdfSaltBase64.length in 16..64) { "Salt enkripsi belum siap" }
      require(config.authVerifier.length in 16..512) { "Verifier sandi belum siap" }

      val docRef =
        db.collection("users").document(uid).collection("devices").document(config.deviceId)
      docPath = docRef.path
      val existing = docRef.get().await()
      val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(80).ifBlank { "Android" }

      if (!existing.exists()) {
        val payload =
          mapOf(
            "userId" to uid,
            "deviceName" to deviceName,
            "pairingCode" to config.pairingCode,
            "kdfSalt" to config.kdfSaltBase64,
            "authVerifier" to config.authVerifier,
            "online" to online,
            "screenOn" to screenOn,
            "projectionActive" to projectionActive,
            "accessibilityActive" to accessibilityActive,
            "screenWidth" to screenWidth.coerceIn(0, 10000),
            "screenHeight" to screenHeight.coerceIn(0, 10000),
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        docRef.set(payload).await()
      } else {
        docRef
          .update(
            mapOf(
              "deviceName" to deviceName,
              "pairingCode" to config.pairingCode,
              "kdfSalt" to config.kdfSaltBase64,
              "authVerifier" to config.authVerifier,
              "online" to online,
              "screenOn" to screenOn,
              "projectionActive" to projectionActive,
              "accessibilityActive" to accessibilityActive,
              "screenWidth" to screenWidth.coerceIn(0, 10000),
              "screenHeight" to screenHeight.coerceIn(0, 10000),
              "updatedAt" to FieldValue.serverTimestamp(),
            )
          )
          .await()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, docPath)
      Result.failure(e)
    }
  }

  suspend fun updateDeviceStatus(
    deviceId: String,
    online: Boolean,
    screenOn: Boolean,
    projectionActive: Boolean,
    accessibilityActive: Boolean,
    screenWidth: Int,
    screenHeight: Int,
  ): Result<Unit> {
    var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/devices/$deviceId"
    return try {
      val uid = requireUserId()
      val docRef = db.collection("users").document(uid).collection("devices").document(deviceId)
      docPath = docRef.path
      docRef
        .update(
          mapOf(
            "online" to online,
            "screenOn" to screenOn,
            "projectionActive" to projectionActive,
            "accessibilityActive" to accessibilityActive,
            "screenWidth" to screenWidth.coerceIn(0, 10000),
            "screenHeight" to screenHeight.coerceIn(0, 10000),
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, docPath)
      Result.failure(e)
    }
  }

  suspend fun publishEncryptedFrame(
    deviceId: String,
    seq: Long,
    ivBase64: String,
    cipherBase64: String,
    width: Int,
    height: Int,
  ): Result<Unit> {
    var docPath =
      "users/${auth.currentUser?.uid ?: "unauthenticated"}/devices/$deviceId/relay/frame"
    return try {
      val uid = requireUserId()
      if (cipherBase64.length > 750_000) {
        return Result.failure(IllegalArgumentException("Ukuran bingkai melebihi batas relai"))
      }
      val frameRef =
        db.collection("users")
          .document(uid)
          .collection("devices")
          .document(deviceId)
          .collection("relay")
          .document("frame")
      docPath = frameRef.path
      val existing = frameRef.get().await()
      if (!existing.exists()) {
        frameRef
          .set(
            mapOf(
              "userId" to uid,
              "seq" to seq,
              "iv" to ivBase64,
              "payload" to cipherBase64,
              "width" to width.coerceIn(0, 10000),
              "height" to height.coerceIn(0, 10000),
              "updatedAt" to FieldValue.serverTimestamp(),
            )
          )
          .await()
      } else {
        frameRef
          .update(
            mapOf(
              "seq" to seq,
              "iv" to ivBase64,
              "payload" to cipherBase64,
              "width" to width.coerceIn(0, 10000),
              "height" to height.coerceIn(0, 10000),
              "updatedAt" to FieldValue.serverTimestamp(),
            )
          )
          .await()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, docPath)
      Result.failure(e)
    }
  }

  suspend fun markCommandStatus(
    deviceId: String,
    commandId: String,
    status: String,
  ): Result<Unit> {
    var docPath =
      "users/${auth.currentUser?.uid ?: "unauthenticated"}/devices/$deviceId/commands/$commandId"
    return try {
      val uid = requireUserId()
      require(status == "executed" || status == "failed") { "Status perintah tidak valid" }
      val cmdRef =
        db.collection("users")
          .document(uid)
          .collection("devices")
          .document(deviceId)
          .collection("commands")
          .document(commandId)
      docPath = cmdRef.path
      cmdRef
        .update(
          mapOf(
            "status" to status,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, docPath)
      Result.failure(e)
    }
  }
}
