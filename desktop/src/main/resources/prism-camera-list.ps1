$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
# Use DirectShow's video input category so the position matches OpenCV CAP_DSHOW.
# Read only the moniker's property bag. Never bind to the capture filter itself.
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;

[ComImport, Guid("29840822-5B84-11D0-BD3B-00A0C911CE86"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface ICreateDevEnum {
    [PreserveSig] int CreateClassEnumerator(ref Guid category, out IEnumMoniker items, int flags);
}

[ComImport, Guid("55272A00-42CB-11CE-8135-00AA004BB851"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IPropertyBag {
    void Read([MarshalAs(UnmanagedType.LPWStr)] string key,
              [MarshalAs(UnmanagedType.Struct)] out object value, IntPtr errors);
}

public static class PrismCameras {
    public static void List() {
        var type = Type.GetTypeFromCLSID(new Guid("62BE5D10-60EB-11D0-BD3B-00A0C911CE86"));
        var devices = (ICreateDevEnum)Activator.CreateInstance(type);
        var video = new Guid("860BB310-5D01-11D0-BD3B-00A0C911CE86");
        IEnumMoniker items;
        int result = devices.CreateClassEnumerator(ref video, out items, 0);
        Marshal.ThrowExceptionForHR(result);
        if (result != 0) return;
        var entry = new IMoniker[1];
        var iid = typeof(IPropertyBag).GUID;
        while (items.Next(1, entry, IntPtr.Zero) == 0) {
            string name = "";
            try {
                object bag, value;
                entry[0].BindToStorage(null, null, ref iid, out bag);
                ((IPropertyBag)bag).Read("FriendlyName", out value, IntPtr.Zero);
                name = Convert.ToString(value);
            } catch (COMException) {
                // Preserve this slot so subsequent camera indices remain correct.
            }
            Console.WriteLine(name.Replace('\r', ' ').Replace('\n', ' '));
        }
    }
}
'@
[PrismCameras]::List()
