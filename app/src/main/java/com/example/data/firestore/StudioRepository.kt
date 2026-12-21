package com.example.data.firestore

import android.content.Context
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

private val ALLOWED_CHAT_MODELS = setOf(
    "gemini-4-carbon",
    "gemini-4-neon",
    "gemini-helium",
    "gemini-3.5-flash-lite",
    "gemini-4-hydrogen"
)

class StudioRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    private fun validateId(id: String): String {
        val cleaned = id.trim()
        require(cleaned.isNotEmpty() && cleaned.length <= 128 && cleaned.matches(Regex("^[a-zA-Z0-9_\\-]+$"))) {
            "Invalid document identifier."
        }
        return cleaned
    }

    suspend fun ensureUserProfile(
        displayName: String,
        email: String?
    ): Result<Unit> {
        val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("Not signed in"))
        val path = "users/$uid"
        return try {
            validateId(uid)
            val docRef = db.collection("users").document(uid)
            val existing = docRef.get().await()
            val safeName = displayName.trim().ifBlank { "Studio Creator" }.take(100)
            val safeEmail = email?.trim()?.take(200)
            if (!existing.exists()) {
                val payload = buildMap<String, Any> {
                    put("userId", uid)
                    put("displayName", safeName)
                    if (!safeEmail.isNullOrBlank()) put("email", safeEmail)
                    put("preferredModel", "gemini-4-carbon")
                    put("createdAt", FieldValue.serverTimestamp())
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                docRef.set(payload).await()
            } else {
                val updates = buildMap<String, Any> {
                    put("displayName", safeName)
                    if (!safeEmail.isNullOrBlank()) put("email", safeEmail)
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                docRef.update(updates).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    fun observeThreads(userId: String): Flow<List<ChatThread>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "User mismatch" }
        val path = "users/$uid/threads"
        emitAll(
            db.collection("users").document(uid).collection("threads")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatThread::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val ex = firestoreError ?: (error as? Exception)
                    if (ex != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(ex, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeMessages(userId: String, threadId: String): Flow<List<ChatMessageEntity>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "User mismatch" }
        val safeThreadId = validateId(threadId)
        val path = "users/$uid/threads/$safeThreadId/messages"
        emitAll(
            db.collection("users").document(uid)
                .collection("threads").document(safeThreadId)
                .collection("messages")
                .orderBy("createdAt", Query.Direction.ASCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatMessageEntity::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val ex = firestoreError ?: (error as? Exception)
                    if (ex != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(ex, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeCreations(userId: String): Flow<List<StudioCreation>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "User mismatch" }
        val path = "users/$uid/creations"
        emitAll(
            db.collection("users").document(uid).collection("creations")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(50)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        StudioCreation::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val ex = firestoreError ?: (error as? Exception)
                    if (ex != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(ex, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun createThread(
        title: String,
        modelId: String,
        roleName: String,
        systemPrompt: String
    ): Result<String> {
        var path = "users/unknown/threads"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid).collection("threads").document()
            path = docRef.path
            val safeModel = if (modelId in ALLOWED_CHAT_MODELS) modelId else "gemini-4-carbon"
            val payload = mapOf(
                "userId" to uid,
                "title" to title.trim().ifBlank { "Studio Chat" }.take(120),
                "modelId" to safeModel,
                "roleName" to roleName.trim().ifBlank { "Studio Assistant" }.take(60),
                "systemPrompt" to systemPrompt.trim().take(2000),
                "messageCount" to 0L,
                "lastPreview" to "",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateThreadConfig(
        threadId: String,
        modelId: String,
        roleName: String,
        systemPrompt: String
    ): Result<Unit> {
        var path = "users/unknown/threads/$threadId"
        return try {
            val uid = requireUserId()
            val safeThreadId = validateId(threadId)
            val docRef = db.collection("users").document(uid).collection("threads").document(safeThreadId)
            path = docRef.path
            val safeModel = if (modelId in ALLOWED_CHAT_MODELS) modelId else "gemini-4-carbon"
            docRef.update(
                mapOf(
                    "modelId" to safeModel,
                    "roleName" to roleName.trim().ifBlank { "Studio Assistant" }.take(60),
                    "systemPrompt" to systemPrompt.trim().take(2000),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun appendTurn(
        threadId: String,
        threadTitleIfFirst: String?,
        modelId: String,
        userText: String,
        modelText: String,
        groundingSources: List<String> = emptyList()
    ): Result<Unit> {
        var path = "users/unknown/threads/$threadId"
        return try {
            val uid = requireUserId()
            val safeThreadId = validateId(threadId)
            val threadRef = db.collection("users").document(uid).collection("threads").document(safeThreadId)
            path = threadRef.path
            val userMsgRef = threadRef.collection("messages").document()
            val modelMsgRef = threadRef.collection("messages").document()
            val safeModel = if (modelId in ALLOWED_CHAT_MODELS) modelId else "gemini-4-carbon"
            val boundedSources = groundingSources.take(20).map { it.take(500) }

            val batch = db.batch()
            batch.set(
                userMsgRef,
                mapOf(
                    "userId" to uid,
                    "role" to "user",
                    "text" to userText.trim().ifBlank { " " }.take(20000),
                    "modelUsed" to safeModel,
                    "groundingSources" to emptyList<String>(),
                    "createdAt" to FieldValue.serverTimestamp()
                )
            )
            batch.set(
                modelMsgRef,
                mapOf(
                    "userId" to uid,
                    "role" to "model",
                    "text" to modelText.trim().ifBlank { " " }.take(20000),
                    "modelUsed" to safeModel,
                    "groundingSources" to boundedSources,
                    "createdAt" to FieldValue.serverTimestamp()
                )
            )
            val threadUpdates = mutableMapOf<String, Any>(
                "messageCount" to FieldValue.increment(2L),
                "lastPreview" to modelText.trim().replace("\n", " ").take(300),
                "modelId" to safeModel,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (!threadTitleIfFirst.isNullOrBlank()) {
                threadUpdates["title"] = threadTitleIfFirst.trim().take(120)
            }
            batch.update(threadRef, threadUpdates)
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteThread(threadId: String): Result<Unit> {
        var path = "users/unknown/threads/$threadId"
        return try {
            val uid = requireUserId()
            val safeThreadId = validateId(threadId)
            val threadRef = db.collection("users").document(uid).collection("threads").document(safeThreadId)
            path = threadRef.path
            val messages = threadRef.collection("messages").get().await()
            val batch = db.batch()
            messages.documents.forEach { batch.delete(it.reference) }
            batch.delete(threadRef)
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun saveCreation(
        kind: String,
        prompt: String,
        modelId: String,
        summary: String,
        aspectRatio: String = "",
        resolution: String = "",
        status: String = "completed"
    ): Result<String> {
        var path = "users/unknown/creations"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid).collection("creations").document()
            path = docRef.path
            val payload = mapOf(
                "userId" to uid,
                "kind" to kind,
                "prompt" to prompt.trim().ifBlank { "Studio task" }.take(2000),
                "modelId" to modelId.trim().ifBlank { "gemini-4-hydrogen" }.take(64),
                "summary" to summary.trim().take(20000),
                "aspectRatio" to aspectRatio.take(16),
                "resolution" to resolution.take(16),
                "status" to status,
                "createdAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateCreationStatus(
        creationId: String,
        summary: String,
        status: String
    ): Result<Unit> {
        var path = "users/unknown/creations/$creationId"
        return try {
            val uid = requireUserId()
            val safeId = validateId(creationId)
            val docRef = db.collection("users").document(uid).collection("creations").document(safeId)
            path = docRef.path
            docRef.update(
                mapOf(
                    "summary" to summary.trim().take(20000),
                    "status" to status
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteCreation(creationId: String): Result<Unit> {
        var path = "users/unknown/creations/$creationId"
        return try {
            val uid = requireUserId()
            val safeId = validateId(creationId)
            val docRef = db.collection("users").document(uid).collection("creations").document(safeId)
            path = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }
}
