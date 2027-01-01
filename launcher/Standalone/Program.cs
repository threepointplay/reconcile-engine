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
    private readonly Button logs = ActionButton("Show logs");
    private readonly Button quit = ActionButton("Quit Clerklet");
    private readonly NotifyIcon tray = new();
    private readonly FlowLayoutPanel actions = new() { Dock = DockStyle.Fill };
    private readonly Label welcome = new() { AutoSize = true, Margin = new Padding(0, 5, 0, 15) };
    private readonly Panel progress = new() { Dock = DockStyle.Fill, Height = 6 };
    private readonly System.Windows.Forms.Timer animate = new() { Interval = 40 };
    private int phase;
    private bool ready, busy, closing, done;
    private record Selection(string Id, string File, Services.Manifest Manifest);
    private Selection? selected;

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
        ClientSize = new Size(438, 185);
        var column = new TableLayoutPanel { Dock = DockStyle.Fill, Padding = new Padding(24), RowCount = 5, ColumnCount = 1 };
        var header = new FlowLayoutPanel { AutoSize = true, Dock = DockStyle.Fill, Margin = Padding.Empty };
        header.Controls.Add(new PictureBox { Image = Icon?.ToBitmap(), Size = new Size(36, 36), SizeMode = PictureBoxSizeMode.Zoom });
        header.Controls.Add(new Label { Text = "Clerklet", Font = new Font(Font.FontFamily, 18, FontStyle.Bold), AutoSize = true });
        column.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        column.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        column.RowStyles.Add(new RowStyle(SizeType.Absolute, 12));
        column.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        column.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        column.Controls.Add(header);
        welcome.Text = Directory.Exists(files.Cluster) ? "Getting Clerklet ready…" : "Setting things up for your first visit.";
        column.Controls.Add(welcome);
        column.Controls.Add(progress);
        column.Controls.Add(status);
        actions.Controls.AddRange([open, backup, restore, logs, quit]);
        actions.AutoSize = true;
        actions.Visible = false;
        column.Controls.Add(actions);
        Controls.Add(column);
        progress.Paint += (_, e) =>
        {
            var width = progress.Width;
            var height = progress.Height;
            if (height < 1 || width < 10) return;
            e.Graphics.SmoothingMode = System.Drawing.Drawing2D.SmoothingMode.AntiAlias;
            using var track = new Pen(Color.FromArgb(213, 230, 218), height)
            {
                StartCap = System.Drawing.Drawing2D.LineCap.Round, EndCap = System.Drawing.Drawing2D.LineCap.Round,
            };
            e.Graphics.DrawLine(track, height / 2, height / 2, width - height / 2, height / 2);
            track.Color = ForeColor;
            var left = height / 2 + (int)((width * .72 - height) * (1 - Math.Cos(phase * Math.PI / 45)) / 2);
            e.Graphics.DrawLine(track, left, height / 2, left + width / 4, height / 2);
        };
        animate.Tick += (_, _) => { phase = (phase + 1) % 90; progress.Invalidate(); };
        animate.Start();
        open.BackColor = ForeColor;
        open.ForeColor = Color.White;
        open.Click += (_, _) => Browse();
        backup.Click += async (_, _) => await EmergencyAsync(false);
        restore.Click += async (_, _) => await EmergencyAsync(true);
        logs.Click += (_, _) => Shell(files.Logs);
        quit.Click += async (_, _) => await QuitAsync();

        var menu = new ContextMenuStrip();
        menu.Items.Add("Open Clerklet", null, (_, _) => Reopen());
        menu.Items.Add("Troubleshooting", null, (_, _) => ShowWindow());
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("Quit Clerklet", null, async (_, _) => await QuitAsync());
        tray.Icon = Icon;
        tray.Text = "Clerklet";
        tray.ContextMenuStrip = menu;
        tray.DoubleClick += (_, _) => Reopen();
        tray.Visible = true;
        services.Stage += stage => status.Text = stage;
        services.Requested += request =>
        {
            if (IsHandleCreated && !closing) BeginInvoke(async () => await HandleAsync(request));
        };
        Shown += async (_, _) => await Launch();
        FormClosing += async (_, e) =>
        {
            if (done || e.CloseReason == CloseReason.WindowsShutDown) return;
            e.Cancel = true;
            if (ready) Hide();
            else await QuitAsync();
        };
        monitor.Tick += (_, _) =>
        {
            if (signal.WaitOne(0)) Reopen();
            if (ready && !busy && !services.Healthy)
                Failed("Clerklet stopped unexpectedly. Quit and reopen it to recover your work.");
        };
        monitor.Start();
    }

    private static Button ActionButton(string text) => new()
    {
        Text = text, AutoSize = true, Padding = new Padding(4), FlatStyle = FlatStyle.Flat,
    };

    private void Reopen()
    {
        if (ready && services.Healthy && !busy && !closing) Browse();
        else ShowWindow();
    }

    private void SetBusy(bool value)
    {
        busy = value;
        open.Enabled = backup.Enabled = restore.Enabled = ready && !busy;
        quit.Enabled = !busy;
    }

    private async Task Launch()
    {
        SetBusy(true);
        try
        {
            await services.OpenAsync(lifetime.Token);
            if (closing) return;
            ready = true;
            if (Shell(services.BrowserLink)) Hide();
            animate.Stop();
            welcome.Visible = progress.Visible = false;
            ClientSize = new Size(535, 265);
            actions.Visible = true;
            if (!Visible) status.Text = "Clerklet is ready. Use these tools if your browser won’t open.";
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
            SetBusy(false);
            if (closing) await Shutdown();
        }
    }

    private void Failed(string message)
    {
        status.Text = message;
        ready = false;
        animate.Stop();
        welcome.Visible = progress.Visible = false;
        ClientSize = new Size(535, 285);
        actions.Visible = true;
        SetBusy(false);
        ShowWindow();
        files.Log("Unavailable");
    }

    private void ShowWindow()
    {
        Show();
        WindowState = FormWindowState.Normal;
        Activate();
    }

    private string? Pick(bool restoring)
    {
        using FileDialog picker = restoring ? new OpenFileDialog() : new SaveFileDialog
        {
            FileName = $"Clerklet {DateTime.Now:yyyy-MM-dd HHmmss}.clerklet",
        };
        picker.Title = restoring ? "Choose a Clerklet backup" : "Back up your work";
        picker.Filter = "Clerklet backup|*.clerklet";
        picker.InitialDirectory = files.Backups;
        picker.RestoreDirectory = true;
        return picker.ShowDialog(this) == DialogResult.OK ? picker.FileName : null;
    }

    private async Task EmergencyAsync(bool restoring)
    {
        SetBusy(true);
        try
        {
            var file = Pick(restoring);
            if (file == null) return;
            if (restoring)
            {
                var info = Services.Inspect(file);
                if (MessageBox.Show(this,
                    $"Restore {Path.GetFileName(file)}? This replaces ALL current workspaces and history. Later changes will disappear from active work. Back up your work and close all Clerklet tabs first. Only restore files you trust.",
                    "Restore from a backup", MessageBoxButtons.YesNo, MessageBoxIcon.Warning,
                    MessageBoxDefaultButton.Button2) != DialogResult.Yes) return;
                status.Text = "Checking and restoring your backup…";
                await services.RestoreAsync(file, info);
                await services.FinishSwitchAsync();
                status.Text = "Your backup has been restored. Check your balances and history.";
                Browse();
            }
            else
            {
                status.Text = "Backing up your work…";
                await services.BackupAsync(file);
                status.Text = "Your backup is ready. It’s unencrypted. Keep it somewhere private.";
            }
        }
        catch (Services.BusyException) { status.Text = WaitMessage; }
        catch (Exception e)
        {
            files.Log($"Backup or restore: {e.GetType().Name}");
            status.Text = "Couldn’t complete the operation. Check free space and the file, then reopen Clerklet to check your work.";
        }
        finally { SetBusy(false); }
    }

    private const string WaitMessage = "Clerklet is still working. Wait for it to finish, then try again.";

    private object Preferences()
    {
        var settings = services.Advice();
        return new { settings.Mode, settings.Endpoint, settings.Model, hasKey = settings.ApiKey.Length > 0 };
    }

    private async Task<object> ExecuteAsync(Services.DesktopRequest request)
    {
        var data = request.Data;
        switch (request.Action)
        {
            case "settings":
                return Preferences();
            case "preferences":
                string Read(string name) => data.GetProperty(name).GetString()?.Trim() ?? "";
                var mode = Read("mode");
                if (mode is not ("off" or "mock" or "live")) throw new InvalidDataException();
                services.SaveAdvice(new(mode, Read("endpoint"), Read("model"), Read("apiKey"), "15"));
                return Preferences();
            case "backup":
                var destination = Pick(false);
                if (destination == null) return new { cancelled = true };
                if (selected != null && string.Equals(destination, selected.File, StringComparison.OrdinalIgnoreCase))
                    return new { error = "Choose a different file to keep your selected backup safe." };
                await services.BackupAsync(destination);
                return new { saved = true };
            case "select":
                selected = null;
                var source = Pick(true);
                if (source == null) return new { cancelled = true };
                selected = new(Guid.NewGuid().ToString("N"), source, Services.Inspect(source));
                return new { selection = selected.Id, file = Path.GetFileName(source), selected.Manifest.Created };
            case "restore":
                if (selected == null || selected.Id != data.GetProperty("selection").GetString())
                    throw new InvalidDataException();
                var choice = selected;
                await services.RestoreAsync(choice.File, choice.Manifest);
                selected = null;
                return new { link = services.RestoredLink };
            case "quit":
                if (!await services.PauseAsync()) throw new Services.BusyException();
                closing = true;
                return new { closing = true };
            default:
                throw new InvalidDataException();
        }
    }

    private async Task HandleAsync(Services.DesktopRequest request)
    {
        if (closing) return;
        if (!ready || busy)
        {
            try { services.Reply(request, new { error = WaitMessage }); }
            catch (Exception e) { files.Log($"Reply: {e.GetType().Name}"); }
            return;
        }
        SetBusy(true);
        try
        {
            object result;
            try { result = await ExecuteAsync(request); }
            catch (Services.BusyException) { result = new { error = WaitMessage }; }
            catch (Exception e)
            {
                files.Log($"Desktop action: {e.GetType().Name}");
                result = new { error = request.Action switch
                {
                    "preferences" => "Check the provider address, model and API key. Use HTTPS or a local loopback address.",
                    "backup" => "Couldn’t save your backup. Check free space and choose another folder.",
                    _ => "Couldn’t open this backup. Select a trusted, compatible file and try again.",
                }};
            }
            services.Reply(request, result);
        }
        catch (Exception e) { files.Log($"Desktop reply: {e.GetType().Name}"); }
        finally
        {
            try { await services.FinishSwitchAsync(); }
            catch (Exception e) { files.Log($"Previous workspace: {e.GetType().Name}"); }
            SetBusy(false);
            if (closing) await Shutdown();
        }
    }

    private void Browse()
    {
        if (Shell(services.BrowserLink)) Hide();
    }

    private bool Shell(string path)
    {
        try
        {
            Process.Start(new ProcessStartInfo(path) { UseShellExecute = true });
            return true;
        }
        catch (Exception e)
        {
            files.Log($"Open: {e.GetType().Name}");
            status.Text = "Check your default browser or file viewer and try opening again.";
            ShowWindow();
            return false;
        }
    }

    private async Task QuitAsync()
    {
        if (closing || (busy && ready)) return;
        if (ready && services.Healthy)
        {
            SetBusy(true);
            try
            {
                if (!await services.PauseAsync())
                {
                    status.Text = WaitMessage;
                    ShowWindow();
                    return;
                }
            }
            catch (Exception e) { files.Log($"Exit: {e.GetType().Name}"); }
            finally { SetBusy(false); }
        }
        closing = true;
        lifetime.Cancel();
        if (!busy) await Shutdown();
    }

    private async Task Shutdown()
    {
        monitor.Stop();
        animate.Stop();
        Enabled = false;
        status.Text = "Closing Clerklet…";
        await Task.Yield();
        try { await services.StopAsync(); }
        catch (Exception e) { files.Log($"Shutdown: {e.GetType().Name}"); }
        tray.Visible = false;
        done = true;
        Close();
    }

    protected override void WndProc(ref Message m)
    {
        // WM_ENDSESSION with a nonzero wParam means Windows committed to sign-out.
        // Do not veto a session change or assume we will get the full time budget.
        if (m.Msg == 0x16 && m.WParam != IntPtr.Zero && !closing)
        {
            closing = true;
            monitor.Stop();
            lifetime.Cancel();
            tray.Visible = false;
            try
            {
                if (!busy && !Task.Run(services.StopAsync).Wait(TimeSpan.FromSeconds(4)))
                    files.Log("Windows shutdown deadline");
            }
            catch (Exception e) { files.Log($"Windows shutdown: {e.GetType().Name}"); }
        }
        base.WndProc(ref m);
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            tray.ContextMenuStrip?.Dispose();
            tray.Dispose();
            animate.Dispose();
            monitor.Dispose();
            lifetime.Dispose();
        }
        base.Dispose(disposing);
    }
}
