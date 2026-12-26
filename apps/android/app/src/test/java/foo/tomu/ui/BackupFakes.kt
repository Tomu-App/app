package foo.tomu.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import java.io.File
import java.io.FileNotFoundException
import org.robolectric.Robolectric

/** The system's file pickers: notes what was asked and answers when the test says so. */
class Pickers : ActivityResultRegistry(), ActivityResultRegistryOwner {
    /** What each picker was started with: the file name of a save, the types of an open. */
    val asked = mutableListOf<Any?>()
    private var request = 0

    /** A device without any app for the picker. */
    var missing = false

    override val activityResultRegistry: ActivityResultRegistry get() = this

    override fun <I, O> onLaunch(
        requestCode: Int,
        contract: ActivityResultContract<I, O>,
        input: I,
        options: ActivityOptionsCompat?,
    ) {
        if (missing) throw ActivityNotFoundException()
        request = requestCode
        asked += input
    }

    /** null: the picker was left without a choice. */
    fun answer(uri: Uri?) {
        dispatchResult(request, if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, Intent().setData(uri))
    }
}

/** The app behind the pickers, with files in the cache directory. */
class FakeDocs : ContentProvider() {
    /** Opening for writing fails; reading still works. */
    var fail = false

    /** The file is emptied, and then the writing fails. */
    var failMidWrite = false

    /** The writing fails, and the file was never touched: the provider writes to a copy first. */
    var failStaged = false

    /** What the provider reports as the size, whatever can be read. null: it does not say. */
    var size: Long? = null
    val modes = mutableListOf<String>()
    val deleted = mutableListOf<Uri>()

    fun uri(name: String): Uri = Uri.parse("content://$AUTHORITY/$name")

    fun file(name: String) = File(context!!.cacheDir, name)

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        modes += mode
        if (mode != "r") {
            if (fail) throw FileNotFoundException("full")
            if (failMidWrite || failStaged) {
                if (failMidWrite) file(uri.lastPathSegment!!).writeBytes(ByteArray(0))
                return ParcelFileDescriptor.open(file(uri.lastPathSegment!!), ParcelFileDescriptor.MODE_READ_ONLY)
            }
        }
        return ParcelFileDescriptor.open(file(uri.lastPathSegment!!), ParcelFileDescriptor.parseMode(mode))
    }

    @Suppress("DEPRECATION")
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (method == "android:deleteDocument") {
            val uri = extras!!.getParcelable<Uri>("uri")!!
            deleted += uri
            file(uri.lastPathSegment!!).delete()
        }
        return Bundle()
    }

    override fun onCreate() = true
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) =
        size?.let { MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(it)) } }
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    companion object {
        private const val AUTHORITY = "foo.tomu.test.docs"

        fun create(): FakeDocs = Robolectric.buildContentProvider(FakeDocs::class.java)
            .create(ProviderInfo().apply { authority = AUTHORITY })
            .get()
    }
}
