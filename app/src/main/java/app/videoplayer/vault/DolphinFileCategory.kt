package app.videoplayer.vault

/** File categories share the authenticated PVID container and encrypted filename metadata. */
enum class DolphinFileCategory(
    val label: String,
    val encryptedExtension: String,
    val encryptedFolderKey: String,
    val decryptedFolderKey: String,
    val pickerMimeType: String
) {
    VIDEO("Videos", "div", "encrypted_folder_uri", "decrypted_folder_uri", "video/*"),
    IMAGE("Images", "gmi", "encrypted_image_folder_uri", "decrypted_image_folder_uri", "image/*"),
    AUDIO("Audio", "dua", "encrypted_audio_folder_uri", "decrypted_audio_folder_uri", "audio/*"),
    DOCUMENT("Documents", "cod", "encrypted_document_folder_uri", "decrypted_document_folder_uri", "*/*"),
    OTHER("Other files", "hto", "encrypted_other_folder_uri", "decrypted_other_folder_uri", "*/*");

    companion object {
        fun fromEncryptedName(name: String): DolphinFileCategory =
            when (name.substringAfterLast('.', "").lowercase()) {
                "div", "pvid" -> VIDEO
                "gmi" -> IMAGE
                "dua" -> AUDIO
                "cod" -> DOCUMENT
                "hto" -> OTHER
                else -> VIDEO
            }
    }
}
