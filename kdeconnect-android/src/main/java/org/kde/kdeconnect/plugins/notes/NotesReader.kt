/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.notes

import android.content.ContentProviderClient
import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.annotation.WorkerThread
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.helpers.JsonHelper.json
import java.io.IOException

/**
 * Turns what Edge Notes' provider says into packets for the laptop.
 *
 * The provider is always taken as "unstable": with a stable one, Android kills this app when Edge Notes dies.
 */
@WorkerThread
class NotesReader(private val resolver: ContentResolver) {

    fun list(held: List<String>): NetworkPacket = try {
        resolver.acquireUnstableContentProviderClient(AUTHORITY)?.use { client ->
            val notes = client.read(NOTES_URI) { cursor ->
                buildList { while (cursor.moveToNext()) add(entry(cursor)) }
            }
            val withdrawn = withdrawn(client, held).map(::JsonPrimitive)
            answer("list").also {
                it["ok"] = true
                // A note can move to the diary between the two reads
                it["notes"] = JsonArray(notes.filter { note -> note["key"] !in withdrawn })
                it["withdrawn"] = JsonArray(withdrawn)
            }
        } ?: listFailed("missing")
    } catch (e: SecurityException) {
        logFailure(e)
        listFailed("denied")
    } catch (e: Exception) {
        logFailure(e)
        listFailed("failed")
    }

    fun note(key: String): NetworkPacket = orGone(key) { client ->
        client.read(uriOf(key)) { if (it.moveToFirst()) note(key, it) else null }
    }

    /** The caller has to close the payload of the packet. */
    fun audio(key: String): NetworkPacket = orGone(key) { client ->
        client.openFile(uriOf(key).buildUpon().appendPath("audio").build(), "r")?.let { file ->
            val size = file.statSize
            if (size > 0) {
                answer("audio", key).also {
                    it.payload = NetworkPacket.Payload(ParcelFileDescriptor.AutoCloseInputStream(file), size)
                }
            } else {
                file.close()
                null
            }
        }
    }

    private fun orGone(key: String, read: (ContentProviderClient) -> NetworkPacket?): NetworkPacket = try {
        resolver.acquireUnstableContentProviderClient(AUTHORITY)?.use(read)
    } catch (e: Exception) {
        logFailure(e)
        null
    } ?: answer("gone", key)

    private fun <T> ContentProviderClient.read(uri: Uri, read: (Cursor) -> T): T {
        val cursor = query(uri, null, null, null, null) ?: throw IOException("No cursor")
        return cursor.use(read)
    }

    private fun withdrawn(client: ContentProviderClient, held: List<String>): List<String> {
        if (held.isEmpty()) return emptyList()
        val asked = Bundle().apply { putStringArray("keys", held.toTypedArray()) }
        return client.call("withdrawn", null, asked)?.getStringArray("keys")?.toList()
            ?: throw IOException("No answer about withdrawn notes")
    }

    private fun entry(cursor: Cursor): JsonObject = buildJsonObject {
        put("key", JsonPrimitive(cursor.text("key")))
        put("status", JsonPrimitive(cursor.text("status")))
        put("revision", JsonPrimitive(cursor.text("revision")))
        put("audioBytes", JsonPrimitive(cursor.number("audioBytes")))
    }

    private fun note(key: String, cursor: Cursor): NetworkPacket = answer("note", key).also {
        it["revision"] = cursor.text("revision")
        it["title"] = cursor.text("title")
        it["createdAt"] = cursor.number("createdAt")
        it["durationMs"] = cursor.number("durationMs")
        it["status"] = cursor.text("status")
        cursor.textOrNull("summary")?.let { summary -> it["summary"] = summary }
        it["segments"] = json.parseToJsonElement(cursor.text("segments")).jsonArray
    }

    private fun Cursor.textOrNull(column: String): String? = getString(getColumnIndexOrThrow(column))
    private fun Cursor.text(column: String): String = textOrNull(column) ?: throw IOException("No $column")
    private fun Cursor.number(column: String): Long = getLong(getColumnIndexOrThrow(column))

    private fun listFailed(why: String) = answer("list").also {
        it["ok"] = false
        it["why"] = why
    }

    /** Only the kind of failure: messages can quote the note, e.g. from the JSON parser. */
    private fun logFailure(e: Exception) {
        Log.w("NotesReader", "Reading Edge Notes failed: ${e.javaClass.simpleName}")
    }

    companion object {
        const val AUTHORITY = "app.edgenotes.notes"
        val NOTES_URI: Uri = Uri.parse("content://$AUTHORITY/notes")

        private fun uriOf(key: String): Uri = NOTES_URI.buildUpon().appendPath(key).build()

        private fun answer(kind: String) = NetworkPacket(NotesPlugin.PACKET_TYPE_NOTES).also { it["kind"] = kind }
        private fun answer(kind: String, key: String) = answer(kind).also { it["key"] = key }
    }
}
