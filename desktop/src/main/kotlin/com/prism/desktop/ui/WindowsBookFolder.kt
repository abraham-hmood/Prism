package com.prism.desktop.ui

import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.COM.COMUtils
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.User32
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.io.File

/** The system IFileOpenDialog in folder mode, owned by the active Prism window. */
internal object WindowsBookFolder {
    private const val PICK_FOLDERS = 0x20
    private const val FORCE_FILESYSTEM = 0x40
    private const val CANCELLED = 0x800704C7.toInt()
    private const val FILESYSTEM_PATH = 0x80058000.toInt()

    // IModalWindow, IFileDialog and IShellItem methods follow IUnknown in their COM tables.
    private class ComObject(ptr: Pointer) : Unknown(ptr), AutoCloseable {
        fun call(slot: Int, arg: Any?): Int {
            val hr = _invokeNativeInt(slot, arrayOf(pointer, arg))
            if (hr < 0 && !(slot == 3 && hr == CANCELLED)) {
                error("Windows folder picker failed (0x${hr.toUInt().toString(16)})")
            }
            return hr
        }

        fun displayName(out: PointerByReference) =
            _invokeNativeInt(5, arrayOf(pointer, FILESYSTEM_PATH, out))

        override fun close() { Release() }
    }

    fun choose(): File? {
        val ole = Ole32.INSTANCE
        COMUtils.checkRC(ole.CoInitializeEx(null, Ole32.COINIT_APARTMENTTHREADED))
        try {
            val result = PointerByReference()
            COMUtils.checkRC(ole.CoCreateInstance(
                Guid.CLSID("{DC1C5A9C-E88A-4DDE-A5A1-60F82A20AEF7}"), null, 1,
                Guid.IID("{D57C7288-D4AD-4768-BE02-9D969532D960}"), result
            ))
            ComObject(result.value).use { dialog ->
                val options = IntByReference()
                dialog.call(10, options) // GetOptions
                dialog.call(9, options.value or PICK_FOLDERS or FORCE_FILESYSTEM)
                dialog.call(17, WString("Choose a CBZ book folder"))
                if (dialog.call(3, User32.INSTANCE.GetForegroundWindow()) == CANCELLED) return null
                dialog.call(20, result) // GetResult
                ComObject(result.value).use { item ->
                    val name = PointerByReference()
                    val hr = item.displayName(name)
                    check(hr >= 0) { "Select a local or mounted folder." }
                    try { return File(name.value.getWideString(0)) }
                    finally { ole.CoTaskMemFree(name.value) }
                }
            }
        } finally {
            ole.CoUninitialize()
        }
    }
}
