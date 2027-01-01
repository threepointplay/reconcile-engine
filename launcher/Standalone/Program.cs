using System.Diagnostics;
using System.Security.Principal;

namespace ReconcileEngine;

internal static class Program
{
    [STAThread]
    private static void Main()
    {
        ApplicationConfiguration.Initialize();
        try
        {
            var sid = WindowsIdentity.GetCurrent().User!.Value;
            using var signal = new EventWaitHandle(false, EventResetMode.AutoReset, @"Local\Clerklet-" + sid, out var first);
            if (!first)
            {
                signal.Set();
                return;
            }
            var local = Environment.GetEnvironmentVariable("LOCALAPPDATA");
            if (string.IsNullOrWhiteSpace(local) || !Path.IsPathFullyQualified(local)) throw new IOException();
            var files = new LocalFiles(Path.Combine(local, "Clerklet"));
            using var exclusive = File.Open(Path.Combine(files.Root, "Running.lock"),
                FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None);
            using var services = new Services(files);
            using var form = new Home(files, services, signal);
            Application.Run(form);
        }
        catch (Exception)
        {
            MessageBox.Show("Clerklet couldn’t open its local folder. Close other copies and check that you can save files in your Windows profile.",
                "Clerklet", MessageBoxButtons.OK, MessageBoxIcon.Warning);
        }
    }
}

internal sealed class Home : Form
{
    private readonly LocalFiles files;
    private readonly Services services;
    private readonly CancellationTokenSource lifetime = new();
    private readonly System.Windows.Forms.Timer monitor = new() { Interval = 600 };
    private readonly Label status = new() { Dock = DockStyle.Fill, Padding = new Padding(0, 10, 0, 0) };
    private readonly Button open = ActionButton("Open Clerklet");
    private readonly Button backup = ActionButton("Back up your work");
    private readonly Button restore = ActionButton("Restore from a backup");
    private readonly Button settings = ActionButton("Settings");
    private readonly Button logs = ActionButton("Show logs");
    private readonly Button quit = ActionButton("Quit Clerklet");
    private bool ready, busy, closing, done, dialog;

    public Home(LocalFiles files, Services services, EventWaitHandle signal)
    {
        this.files = files;
        this.services = services;
        Text = "Clerklet";
        Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
        Font = new Font("Segoe UI", 10.5f);
        BackColor = Color.FromArgb(247, 250, 244);
        ForeColor = Color.FromArgb(37, 77, 69);
        StartPosition = FormStartPosition.CenterScreen;
        FormBorderStyle = FormBorderStyle.FixedSingle;
        MaximizeBox = false;
        ClientSize = new Size(514, 258);
        var column = new TableLayoutPanel { Dock = DockStyle.Fill, Padding = new Padding(22), RowCount = 4 };
        var header = new FlowLayoutPanel { AutoSize = true };
        header.Controls.Add(new PictureBox { Image = Icon?.ToBitmap(), Size = new Size(36, 36), SizeMode = PictureBoxSizeMode.Zoom });
        header.Controls.Add(new Label { Text = "Clerklet", Font = new Font(Font.FontFamily, 18, FontStyle.Bold), AutoSize = true });
        column.Controls.Add(header);
        column.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        column.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        column.Controls.Add(status);
        column.Controls.Add(Row(open, backup, restore));
        column.Controls.Add(Row(settings, logs, quit));
        Controls.Add(column);
        open.BackColor = ForeColor;
        open.ForeColor = Color.White;
        open.Click += (_, _) => Browse();
        backup.Click += async (_, _) => await Transfer(false);
        restore.Click += async (_, _) => await Transfer(true);
        logs.Click += (_, _) => Shell(files.Logs);
        settings.Click += (_, _) => Settings();
        services.SettingsRequested += () =>
        {
            if (IsHandleCreated && !closing) BeginInvoke(Settings);
        };
        quit.Click += (_, _) => Close();
        Shown += async (_, _) => await Launch();
        FormClosing += async (_, e) =>
        {
            if (done) return;
            e.Cancel = true;
            if (closing || (busy && ready)) return;
            closing = true;
            monitor.Stop();
            lifetime.Cancel();
            Enabled = false;
            status.Text = "Closing Clerklet…";
            if (!busy) await Shutdown();
        };
        monitor.Tick += (_, _) =>
        {
            if (signal.WaitOne(0))
            {
                ShowWindow();
                if (ready && services.Healthy && !busy && !dialog) Browse();
            }
            if (ready && !busy && !services.Healthy)
            {
                ShowWindow();
                Failed("Clerklet stopped unexpectedly. Quit and reopen it to recover your work.");
            }
        };
        monitor.Start();
        ControlsEnabled(false);
    }

    private static Button ActionButton(string text) => new()
    {
        Text = text, AutoSize = true, Padding = new Padding(4), FlatStyle = FlatStyle.Flat,
    };

    private static FlowLayoutPanel Row(params Control[] controls)
    {
        var row = new FlowLayoutPanel { AutoSize = true, Dock = DockStyle.Fill };
        row.Controls.AddRange(controls);
        return row;
    }

    private void ControlsEnabled(bool enabled)
    {
        open.Enabled = settings.Enabled = backup.Enabled = restore.Enabled = enabled;
    }

    private async Task Launch()
    {
        busy = true;
        status.Text = Directory.Exists(files.Cluster) ? "Getting Clerklet ready…" : "Setting things up for your first visit…";
        try
        {
            await services.OpenAsync(lifetime.Token);
            if (closing) return;
            ready = true;
            ControlsEnabled(true);
            status.Text = "Clerklet is ready. Keep this window open while you work.";
            Browse();
        }
        catch (Exception error)
        {
            files.Log($"Startup: {error.GetType().Name}");
            if (!closing) Failed(error switch
            {
                Services.AddressInUseException => "Another app is using Clerklet’s address. Quit and try again after closing the other app.",
                InvalidDataException => "Clerklet couldn’t read this copy of your work. Keep the data folder and use the newest compatible release. See Start here for recovery.",
                System.Security.Cryptography.CryptographicException => "Windows couldn’t unlock your work. Sign in with the Windows account you used to set it up.",
                _ => "Clerklet couldn’t open your work. Check free space and extract the full ZIP. Quit and try again. See Show logs for details.",
            });
        }
        finally
        {
            busy = false;
            if (closing) await Shutdown();
        }
    }

    private void Failed(string message)
    {
        status.Text = message;
        ready = false;
        ControlsEnabled(false);
        files.Log("Unavailable");
    }

    private void ShowWindow()
    {
        WindowState = FormWindowState.Normal;
        Activate();
    }

    private void Settings()
    {
        if (busy || !ready || closing || dialog) return;
        dialog = true;
        ShowWindow();
        using var form = new AiSettingsForm(services.Advice(), desktop: true);
        if (form.ShowDialog(this) == DialogResult.OK)
        {
            try
            {
                services.SaveAdvice(form.Settings!);
                status.Text = "Ask Clerklet settings saved.";
            }
            catch (Exception e)
            {
                files.Log($"Settings: {e.GetType().Name}");
                status.Text = "Couldn’t apply settings. Quit and reopen Clerklet before asking for advice.";
            }
        }
        dialog = false;
    }

    private async Task Transfer(bool restoring)
    {
        using FileDialog picker = restoring ? new OpenFileDialog() : new SaveFileDialog
        {
            FileName = $"Clerklet {DateTime.Now:yyyy-MM-dd HHmmss}.clerklet",
        };
        picker.Filter = "Clerklet backup|*.clerklet";
        picker.InitialDirectory = files.Backups;
        if (picker.ShowDialog(this) != DialogResult.OK) return;
        if (restoring && MessageBox.Show(this,
            "Restore all workspaces from this backup? Close your Clerklet tabs first. Your current data will be kept separately. Only restore files you trust.",
            "Restore from a backup", MessageBoxButtons.YesNo, MessageBoxIcon.Warning,
            MessageBoxDefaultButton.Button2) != DialogResult.Yes) return;
        busy = true;
        ControlsEnabled(false);
        quit.Enabled = false;
        status.Text = restoring ? "Checking and restoring your backup…" : "Backing up your work…";
        try
        {
            if (restoring)
            {
                await services.RestoreAsync(picker.FileName);
                status.Text = "Your backup has been restored. Check your balances and history.";
                Browse();
            }
            else
            {
                await services.BackupAsync(picker.FileName);
                status.Text = "Your backup is ready. Keep a copy somewhere safe.";
            }
        }
        catch (Exception e)
        {
            files.Log($"Backup or restore: {e.GetType().Name}");
            status.Text = restoring
                ? "Couldn’t restore this file. Your previous data is still selected. Try a trusted, compatible backup."
                : "Couldn’t save your backup. Check free space and choose another folder.";
        }
        finally
        {
            busy = false;
            quit.Enabled = true;
            ControlsEnabled(services.Healthy);
        }
    }

    private void Browse() => Shell(services.Address);

    private void Shell(string path)
    {
        try { Process.Start(new ProcessStartInfo(path) { UseShellExecute = true }); }
        catch (Exception e)
        {
            files.Log($"Open: {e.GetType().Name}");
            status.Text = "Please open this address yourself: " + path;
        }
    }

    private async Task Shutdown()
    {
        await Task.Yield();
        try { await services.StopAsync(); }
        catch (Exception e) { files.Log($"Shutdown: {e.GetType().Name}"); }
        done = true;
        Close();
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            monitor.Dispose();
            lifetime.Dispose();
        }
        base.Dispose(disposing);
    }
}
