package ly.anoma.hex.backup

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** What a backup holds: each settings file's values by name, and each kept file's bytes by its place in the backup. */
internal data class BackupContents(val settings: Map<String, Map<String, Any?>>, val files: Map<String, ByteArray>)

/** One file with everything Hex learned and every setting, made on this phone and opened by Settings › Privacy › Import
 * a backup on this phone or another, so a reinstall or a new phone starts where you left off. The speech models, the
 * clipboard history, how far setup got and the feedback id are left out: models download again, and the rest belongs
 * to this install. Nothing in it leaves the phone unless you send the file somewhere. */
internal object HexBackup {
    const val MIME_TYPE = "application/zip"
    const val FILE_NAME = "hex-backup.zip"
    private const val MANIFEST = "hex-backup"
    private const val FORMAT = 1
    private const val SETTINGS = "settings/"
    private const val FILES = "files/"
    private const val NO_BACKUP = "nobackup/"
    private const val MOZC_PROFILE = "mozc/profile"
    /** A backup is a few megabytes at most; anything far larger isn't one of ours. */
    private const val MAX_BYTES = 64L shl 20

    /** Settings files a backup keeps: dictation and keyboard settings with what they learned, how you touch the keys,
     * and the emoji you used last. */
    val SETTINGS_FILES = listOf("speech", "typing", "adaptiveTouch", "androidx.emoji2.emojipicker.preferences")
    /** Files under filesDir that a backup keeps. */
    private val KEPT_FILES = listOf("imported-words.txt")
    /** Files under noBackupFilesDir that a backup keeps; Mozc's learned conversions are a folder. */
    private val KEPT_NO_BACKUP = listOf("writing-samples.json")

    class NotABackup : IOException()

    fun write(out: OutputStream, contents: BackupContents) {
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST)); zip.write("Hex backup $FORMAT\n".toByteArray()); zip.closeEntry()
            for ((name, values) in contents.settings.toSortedMap()) {
                zip.putNextEntry(ZipEntry(SETTINGS + name)); zip.write(encode(values)); zip.closeEntry()
            }
            for ((path, bytes) in contents.files.toSortedMap()) {
                require(allowedFile(path)) { path }
                zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
            }
        }
    }

    /** Reads a whole backup, or throws [NotABackup] when the file isn't one Hex made or holds anything unexpected. */
    fun read(input: InputStream): BackupContents {
        val settings = sortedMapOf<String, Map<String, Any?>>()
        val files = sortedMapOf<String, ByteArray>()
        var manifest = false
        var total = 0L
        try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val bytes = ByteArrayOutputStream().also { buffer ->
                        val chunk = ByteArray(16 shl 10)
                        while (true) {
                            val n = zip.read(chunk); if (n < 0) break
                            total += n; if (total > MAX_BYTES) throw NotABackup()
                            buffer.write(chunk, 0, n)
                        }
                    }.toByteArray()
                    val name = entry.name
                    when {
                        name == MANIFEST -> manifest = String(bytes).trim() == "Hex backup $FORMAT"
                        name.startsWith(SETTINGS) && name.removePrefix(SETTINGS) in SETTINGS_FILES ->
                            settings[name.removePrefix(SETTINGS)] = decode(bytes)
                        allowedFile(name) -> files[name] = bytes
                        else -> throw NotABackup()
                    }
                }
            }
        } catch (e: NotABackup) { throw e } catch (_: Exception) { throw NotABackup() }
        if (!manifest) throw NotABackup()
        return BackupContents(settings, files)
    }

    /** Whether [path] is a place a backup may write: one of the kept files, or a plain file inside Mozc's profile. */
    internal fun allowedFile(path: String): Boolean {
        if (path in KEPT_FILES.map { FILES + it } || path in KEPT_NO_BACKUP.map { NO_BACKUP + it }) return true
        val inProfile = path.removePrefix("$NO_BACKUP$MOZC_PROFILE/").takeIf { it != path } ?: return false
        val parts = inProfile.split('/')
        return parts.none { it.isEmpty() || it == "." || it == ".." || '\\' in it }
    }

    private const val STRING = 1; private const val INT = 2; private const val LONG = 3
    private const val FLOAT = 4; private const val BOOLEAN = 5; private const val SET = 6

    internal fun encode(values: Map<String, Any?>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            val kept = values.filterValues { it != null }.toSortedMap()
            out.writeInt(kept.size)
            for ((key, value) in kept) {
                text(out, key)
                when (value) {
                    is String -> { out.writeByte(STRING); text(out, value) }
                    is Int -> { out.writeByte(INT); out.writeInt(value) }
                    is Long -> { out.writeByte(LONG); out.writeLong(value) }
                    is Float -> { out.writeByte(FLOAT); out.writeFloat(value) }
                    is Boolean -> { out.writeByte(BOOLEAN); out.writeBoolean(value) }
                    is Set<*> -> { out.writeByte(SET); out.writeInt(value.size); value.forEach { text(out, it as String) } }
                    else -> throw IllegalArgumentException(key)
                }
            }
        }
        return bytes.toByteArray()
    }

    internal fun decode(bytes: ByteArray): Map<String, Any?> {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val count = input.readInt()
        if (count < 0) throw NotABackup()
        val values = LinkedHashMap<String, Any?>()
        repeat(count) {
            val key = text(input)
            values[key] = when (input.readByte().toInt()) {
                STRING -> text(input)
                INT -> input.readInt()
                LONG -> input.readLong()
                FLOAT -> input.readFloat()
                BOOLEAN -> input.readBoolean()
                SET -> { val n = input.readInt(); if (n < 0) throw NotABackup(); (0 until n).mapTo(LinkedHashSet()) { text(input) } }
                else -> throw NotABackup()
            }
        }
        if (input.read() != -1) throw NotABackup()
        return values
    }

    private fun text(out: DataOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8); out.writeInt(bytes.size); out.write(bytes)
    }

    private fun text(input: DataInputStream): String {
        val size = input.readInt()
        if (size < 0 || size > input.available()) throw NotABackup()
        return ByteArray(size).also { input.readFully(it) }.toString(Charsets.UTF_8)
    }

    /** Everything this phone's Hex would put in a backup now. */
    fun collect(context: Context): BackupContents {
        val app = context.applicationContext
        val settings = SETTINGS_FILES.associateWith { name ->
            app.getSharedPreferences(name, Context.MODE_PRIVATE).all.filterValues { it != null }
        }.filterValues { it.isNotEmpty() }
        val files = sortedMapOf<String, ByteArray>()
        KEPT_FILES.forEach { name -> File(app.filesDir, name).takeIf { it.isFile }?.let { files[FILES + name] = it.readBytes() } }
        KEPT_NO_BACKUP.forEach { name -> File(app.noBackupFilesDir, name).takeIf { it.isFile }?.let { files[NO_BACKUP + name] = it.readBytes() } }
        val profile = File(app.noBackupFilesDir, MOZC_PROFILE)
        profile.walkTopDown().filter { it.isFile }.forEach { file ->
            files["$NO_BACKUP$MOZC_PROFILE/" + file.relativeTo(profile).invariantSeparatorsPath] = file.readBytes()
        }
        return BackupContents(settings, files)
    }

    /** Replaces this phone's settings and kept files with the backup's. Settings files and kept files the backup doesn't
     * have are cleared, so the phone ends up as the backup was; Mozc's profile is replaced whole. Hex must restart
     * after this, since the keyboard holds some of it in memory. */
    fun restore(context: Context, backup: BackupContents) {
        val app = context.applicationContext
        for (name in SETTINGS_FILES) {
            val edit = app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            backup.settings[name].orEmpty().forEach { (key, value) ->
                when (value) {
                    is String -> edit.putString(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Set<*> -> edit.putStringSet(key, value.map { it as String }.toSet())
                }
            }
            edit.commit()
        }
        KEPT_FILES.forEach { name -> replace(File(app.filesDir, name), backup.files[FILES + name]) }
        KEPT_NO_BACKUP.forEach { name -> replace(File(app.noBackupFilesDir, name), backup.files[NO_BACKUP + name]) }
        val profile = File(app.noBackupFilesDir, MOZC_PROFILE)
        profile.deleteRecursively()
        profile.mkdirs()
        backup.files.filterKeys { it.startsWith("$NO_BACKUP$MOZC_PROFILE/") }.forEach { (path, bytes) ->
            replace(File(profile, path.removePrefix("$NO_BACKUP$MOZC_PROFILE/")), bytes)
        }
    }

    /** Writes [bytes] to [file] through a temporary file beside it, or deletes the file when there are none. */
    private fun replace(file: File, bytes: ByteArray?) {
        if (bytes == null) { file.delete(); return }
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".restoring")
        temp.writeBytes(bytes)
        if (!temp.renameTo(file)) { temp.delete(); throw IOException(file.name) }
    }
}
