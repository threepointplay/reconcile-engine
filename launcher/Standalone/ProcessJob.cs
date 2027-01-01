using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace ReconcileEngine;

// Windows closes the last job handle on a launcher crash. Children inherit job
// membership, including the database workers, but the user's browser never does.
internal sealed class ProcessJob : IDisposable
{
    private readonly SafeFileHandle handle = CreateJobObject(IntPtr.Zero, null);

    public ProcessJob()
    {
        // JOBOBJECT_EXTENDED_LIMIT_INFORMATION, Windows x64.
        var limits = new byte[144];
        BitConverter.GetBytes(0x2000u).CopyTo(limits, 16); // JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
        if (handle.IsInvalid || !SetInformationJobObject(handle, 9, limits, limits.Length))
            throw new Win32Exception();
    }

    public void Add(Process process)
    {
        if (!AssignProcessToJobObject(handle, process.SafeHandle) && !process.HasExited)
        {
            var error = new Win32Exception();
            process.Kill();
            throw error;
        }
    }

    public bool Owns(Process process) =>
        IsProcessInJob(process.SafeHandle, handle, out var member) && member;

    public void Dispose() => handle.Dispose();

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern SafeFileHandle CreateJobObject(IntPtr security, string? name);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool SetInformationJobObject(SafeFileHandle job, int info, byte[] limits, int length);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool AssignProcessToJobObject(SafeFileHandle job, SafeProcessHandle process);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool IsProcessInJob(SafeProcessHandle process, SafeFileHandle job, out bool member);
}
