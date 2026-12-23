package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StorageTest {
    private val root = "/storage/emulated/0"

    @Test fun `el mapa suma subcarpetas y separa archivos sueltos`() {
        val files = listOf(FileEntry("$root/DCIM/Camera/a.jpg", 10, 0), FileEntry("$root/DCIM/b.mp4", 30, 0), FileEntry("$root/nota.txt", 1, 0), FileEntry("${root}x/no.txt", 99, 0))
        val top = StorageMap.children(files, root)
        assertEquals(listOf("DCIM" to 40L, "nota.txt" to 1L), top.map { it.name to it.bytes })
        assertNull(top[0].file)
        assertEquals("$root/nota.txt", top[1].file?.path)
        assertEquals(listOf("b.mp4", "Camera"), StorageMap.children(files, "$root/DCIM").map { it.name })
        assertEquals(FileCategory.OTHER, StorageMap.byCategory(listOf(FileEntry("/x/a.xyz", 3, 0))).single().first)
    }

    @Test fun `de los chats solo se ofrece multimedia, nunca las copias de seguridad`() {
        val wa = "$root/Android/media/com.whatsapp/WhatsApp"
        assertEquals(ChatMedia.VIDEOS, ChatRules.classify(root, "$wa/Media/WhatsApp Video/Sent/a.mp4"))
        assertEquals(ChatMedia.STATUSES, ChatRules.classify(root, "$wa/Media/.Statuses/a.jpg"))
        assertEquals(ChatMedia.VOICE, ChatRules.classify(root, "$wa/Media/WhatsApp Voice Notes/202601/a.opus"))
        assertEquals(ChatMedia.DOCUMENTS, ChatRules.classify(root, "$root/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Documents/a.pdf"))
        listOf(
            "$wa/Databases/msgstore.db.crypt15", "$wa/Backups/wa.db", "$wa/Media/WhatsApp Video/.nomedia", "$wa/Media/WhatsApp Video/../../Databases/x",
            "$root/Android/media/com.otra.app/WhatsApp/Media/WhatsApp Video/a.mp4", "$root/DCIM/a.jpg", "$wa/Media/WhatsApp Profile Photos/a.jpg",
        ).forEach { assertNull(ChatRules.classify(root, it), it) }
    }

    @Test fun `solo es residuo la carpeta de una app que no esta`() {
        val all = ResidueRules.parse("data com.vieja.app 100\nmedia com.vieja.app 500\ndata com.puesta.app 9\nobb ../x 5\nsystem com.a.b 1\ndata com.android.shell 3\ndata com.a.b no")
        assertEquals(listOf("media" to "com.vieja.app", "data" to "com.vieja.app"), ResidueRules.orphans(all, setOf("com.puesta.app")).map { it.area to it.packageName })
        assertTrue(ResidueRules.orphans(all, emptySet()).first().mayHoldMemories)
    }

    @Test fun `agrupa tomas parecidas y cercanas y propone conservar la mejor`() {
        val a = PhotoPrint(1, 0, 100, 10, 0b1111L); val b = PhotoPrint(2, 5_000, 400, 9, 0b1110L)
        val later = PhotoPrint(3, 3_600_000, 100, 10, 0b1111L); val other = PhotoPrint(4, 6_000, 100, 10, -1L)
        assertEquals(listOf(listOf(2L, 1L)), SimilarPhotos.groups(listOf(a, later, other, b)).map { g -> g.map { it.id } })
        assertEquals(listOf(1L, 2L, 4L), SimilarPhotos.candidates(listOf(a, later, other, b)) { it.takenAt }.map { it.id })
        assertNull(SimilarPhotos.hash(IntArray(72)), "una imagen lisa no tiene huella")
        assertEquals(-1L, SimilarPhotos.hash(IntArray(72) { 200 - it % 9 * 10 }))
    }

    @Test fun `una cadena de fotos parecidas no junta los extremos`() {
        // Cada una se parece a la siguiente (6 bits), pero la primera y la tercera ya no (12).
        val chain = listOf(0L, 0b111111L, 0b111111111111L).mapIndexed { i, h -> PhotoPrint(i + 1L, i * 1_000L, 100L - i, 10, h) }
        assertEquals(listOf(listOf(1L, 2L)), SimilarPhotos.groups(chain).map { g -> g.map { it.id } })
        // Tampoco por tiempo: a 9 minutos de la vecina pero a 18 de la que se conserva.
        val slow = List(3) { PhotoPrint(it + 1L, it * 9 * 60_000L, 100L - it, 10, 5L) }
        assertEquals(listOf(listOf(1L, 2L)), SimilarPhotos.groups(slow).map { g -> g.map { it.id } })
    }

    @Test fun `si la foto que se conserva ya no esta no se envian las demas`() {
        val groups = listOf(listOf(1L, 2L, 3L), listOf(4L, 5L))
        assertEquals(setOf(5L), SimilarPhotos.sendable(groups, setOf(2L, 3L, 5L), alive = setOf(2L, 3L, 4L, 5L)))
        assertEquals(setOf(2L, 5L), SimilarPhotos.sendable(groups, setOf(2L, 5L), alive = setOf(2L, 3L, 4L, 5L)))
        assertEquals(setOf(4L, 5L), SimilarPhotos.sendable(groups, setOf(4L, 5L), alive = setOf(4L, 5L)), "elegidas todas a mano")
    }

    @Test fun `las copias de seguridad de los chats no se tocan por ninguna via`() {
        listOf("$root/WhatsApp/Databases/msgstore.db.crypt15", "$root/whatsapp business/backups/x.zip", "$root/Android/media/com.whatsapp/WhatsApp/Databases/a", "$root/Android/media/com.whatsapp/WhatsApp/accounts/1001/Databases/a").forEach { assertTrue(ChatRules.isBackup(it), it) }
        assertTrue(!ChatRules.isBackup("$root/WhatsApp/Media/WhatsApp Video/a.mp4") && !ChatRules.isBackup("$root/Databases/a.db"))
        val all = listOf(Residue("media", "com.whatsapp", 9), Residue("media", "com.WhatsApp.w4b", 9), Residue("data", "com.whatsapp", 1))
        assertEquals(listOf("data"), ResidueRules.orphans(all, emptySet()).map { it.area })
        assertTrue(!ResidueRules.canDelete("media", "com.whatsapp"))
    }

    @Test fun `una carpeta con otras mayusculas es de la misma app`() {
        val all = listOf(Residue("data", "com.Foo.App", 1), Residue("data", "com.Android.Shell", 1))
        assertTrue(ResidueRules.orphans(all, setOf("com.foo.app")).isEmpty())
    }

    @Test fun `lo que esta en la papelera nunca es la copia que se conserva`() {
        val trashed = FileEntry("$root/DCIM/Camera/.trashed-1767000000-a.jpg", 5_000_000, 1); val alive = FileEntry("$root/DCIM/Camera/a.jpg", 5_000_000, 2)
        assertTrue(JunkRules.isTrashed(trashed)); assertTrue(JunkRules.isTrashed(FileEntry("$root/MIUI/Gallery/cloud/.trashBin/a.jpg", 1, 0)))
        assertTrue(!JunkRules.isTrashed(alive) && !JunkRules.isTrashed(FileEntry("$root/trash.txt", 1, 0)))
        assertTrue(JunkRules.duplicateCandidates(listOf(trashed, alive)).isEmpty())
    }
}
