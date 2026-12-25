package foo.tomu.core.sync

import foo.tomu.core.id22
import foo.tomu.core.key43
import foo.tomu.core.labelDoc
import foo.tomu.core.listDoc
import foo.tomu.core.protocol.ShareLink
import foo.tomu.core.store.Origin
import org.junit.Assert.assertEquals
import org.junit.Test

private val A = id22("A")
private val B = id22("B")
private val L1 = id22("L1")
private val L2 = id22("L2")
private val K1 = key43("K1")

private fun run(vararg docs: DocRecord, tombstones: Set<String> = emptySet()) =
    reconcile(docs.toList()) { it in tombstones }

class ReconcileTest {
    @Test
    fun `unknown member of a shared label is added with its key`() {
        assertEquals(Reconciled(listOf(ShareLink(L1, K1)), emptyList()), run(labelDoc(A, listOf(L1 to K1))))
    }

    @Test
    fun `a member known as a record is not added again`() {
        assertEquals(emptyList<ShareLink>(), run(labelDoc(A, listOf(L1 to K1)), listDoc(L1, Origin.LABEL)).add)
    }

    @Test
    fun `a member in several labels is added once`() {
        assertEquals(
            listOf(ShareLink(L1, K1)),
            run(labelDoc(A, listOf(L1 to K1)), labelDoc(B, listOf(L1 to K1))).add,
        )
    }

    @Test
    fun `list that only came through a label disappears when no label has it any more`() {
        assertEquals(listOf(L1), run(labelDoc(A, emptyList()), listDoc(L1, Origin.LABEL)).remove)
    }

    @Test
    fun `own and single-link lists stay`() {
        assertEquals(
            emptyList<String>(),
            run(labelDoc(A, emptyList()), listDoc(L1, Origin.OWN), listDoc(L2, Origin.LINK)).remove,
        )
    }

    @Test
    fun `list stays while a second label still has it`() {
        assertEquals(
            emptyList<String>(),
            run(labelDoc(A, emptyList()), labelDoc(B, listOf(L1 to K1)), listDoc(L1, Origin.LABEL)).remove,
        )
    }

    @Test
    fun `tombstoned lists are never added again`() {
        assertEquals(emptyList<ShareLink>(), run(labelDoc(A, listOf(L1 to K1)), tombstones = setOf(L1)).add)
    }

    @Test
    fun `a label whose kind is still unknown counts as no label`() {
        val unknown = newDocRecord(A, K1, Origin.LINK, null)
        assertEquals(Reconciled(emptyList(), emptyList()), run(unknown))
        assertEquals(Reconciled(emptyList(), emptyList()), run(unknown, listDoc(L1, Origin.OWN)))
    }
}
