using System.ComponentModel;
using System.Diagnostics;
using System.Drawing;

namespace ReconcileEngine;

internal sealed class LauncherForm : Form
{
    private static readonly Color Ink = Color.FromArgb(20, 37, 57);
    private static readonly Color Muted = Color.FromArgb(66, 86, 107);
    private static readonly Color Green = Color.FromArgb(18, 104, 81);
    private static readonly Color Red = Color.FromArgb(152, 40, 36);
    private readonly Workspace workspace;
    private readonly CancellationTokenSource lifetime = new();
    private readonly System.Windows.Forms.Timer poll = new() { Interval = 8000 };
    private readonly Label dockerStatus = new();
    private readonly Label databaseStatus = new();
    private readonly Label applicationStatus = new();
    private readonly Label message = new();
    private readonly Button start = new() { Text = "Start Application" };
    private readonly Button open = new() { Text = "Open Application", Enabled = false };
    private readonly Button logs = new() { Text = "View Logs", Enabled = false };
    private readonly Button stop = new() { Text = "Stop Application", Enabled = false };
    private readonly Button aiSettings = new() { Text = "AI Settings" };
    private WorkspaceStatus status = new("Checking", "Unknown", "Not started", null);
    private bool busy;
    private bool refreshing;
    private int operation;

    public LauncherForm(Workspace workspace)
    {
        this.workspace = workspace;
        Text = "Reconcile Engine";
        Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
        Font = new Font("Segoe UI", 10F);
        AutoScaleMode = AutoScaleMode.Dpi;
        StartPosition = FormStartPosition.CenterScreen;
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = false;
        ClientSize = new Size(515, 400);
        BackColor = Color.FromArgb(244, 247, 250);
        ForeColor = Ink;
        Controls.Add(BuildLayout());
        AcceptButton = start;

        Shown += async (_, _) =>
        {
            poll.Start();
            await RefreshAsync();
        };
        poll.Tick += async (_, _) => await RefreshAsync();
        start.Click += async (_, _) => await RunAsync(StartAsync);
        open.Click += async (_, _) => await RunAsync(OpenAsync);
        logs.Click += async (_, _) => await RunAsync(ViewLogsAsync);
        stop.Click += async (_, _) => await RunAsync(StopAsync);
        aiSettings.Click += async (_, _) => await RunAsync(ConfigureAiAsync);
        FormClosed += (_, _) =>
        {
            poll.Dispose();
            lifetime.Cancel();
        };
    }

    private TableLayoutPanel BuildLayout()
    {
        var layout = new TableLayoutPanel
        {
            ColumnCount = 1,
            RowCount = 5,
            Dock = DockStyle.Fill,
            Padding = new Padding(24, 16, 24, 14),
        };
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 42));
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 29));
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 108));
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 121));
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        layout.Controls.Add(new Label
        {
            Text = "Reconcile Engine",
            Font = new Font("Segoe UI Semibold", 22F),
            Dock = DockStyle.Fill,
        }, 0, 0);
        layout.Controls.Add(new Label
        {
            Text = $"Version {Application.ProductVersion.Split('+')[0]}",
            ForeColor = Muted,
            Dock = DockStyle.Fill,
        }, 0, 1);

        var states = new TableLayoutPanel
        {
            Dock = DockStyle.Fill,
            ColumnCount = 2,
            RowCount = 3,
            Padding = new Padding(10, 2, 10, 2),
            BackColor = Color.White,
        };
        states.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 45));
        states.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 55));
        AddStatusRow(states, 0, "Docker environment", dockerStatus);
        AddStatusRow(states, 1, "Database", databaseStatus);
        AddStatusRow(states, 2, "Application", applicationStatus);
        layout.Controls.Add(states, 0, 2);

        var actions = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 2, RowCount = 3 };
        actions.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50));
        actions.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50));
        actions.RowStyles.Add(new RowStyle(SizeType.Percent, 100F / 3));
        actions.RowStyles.Add(new RowStyle(SizeType.Percent, 100F / 3));
        actions.RowStyles.Add(new RowStyle(SizeType.Percent, 100F / 3));
        AddButton(actions, start, 0, 0);
        AddButton(actions, open, 1, 0);
        AddButton(actions, logs, 0, 1);
        AddButton(actions, stop, 1, 1);
        AddButton(actions, aiSettings, 0, 2);
        actions.SetColumnSpan(aiSettings, 2);
        start.BackColor = Color.FromArgb(24, 75, 112);
        start.ForeColor = Color.White;
        layout.Controls.Add(actions, 0, 3);

        message.Dock = DockStyle.Fill;
        message.Padding = new Padding(3, 5, 3, 0);
        layout.Controls.Add(message, 0, 4);
        SetStatus(status);
        SetMessage("Start the workspace, then open it in your browser.");
        return layout;
    }

    private static void AddStatusRow(TableLayoutPanel table, int row, string name, Label value)
    {
        table.RowStyles.Add(new RowStyle(SizeType.Percent, 100F / 3));
        table.Controls.Add(new Label { Text = name, Dock = DockStyle.Fill, TextAlign = ContentAlignment.MiddleLeft }, 0, row);
        value.Dock = DockStyle.Fill;
        value.TextAlign = ContentAlignment.MiddleLeft;
        value.Font = new Font("Segoe UI Semibold", 10F);
        value.AccessibleName = name;
        table.Controls.Add(value, 1, row);
    }

    private static void AddButton(TableLayoutPanel table, Button button, int column, int row)
    {
        button.Dock = DockStyle.Fill;
        button.FlatStyle = FlatStyle.Flat;
        button.FlatAppearance.BorderColor = Color.FromArgb(153, 174, 192);
        button.BackColor = Color.White;
        table.Controls.Add(button, column, row);
    }

    private void SetStatus(WorkspaceStatus current)
    {
        status = current;
        SetStatusLabel(dockerStatus, current.Docker, current.Docker == "Ready");
        SetStatusLabel(databaseStatus, current.Database, current.Database == "Healthy");
        SetStatusLabel(applicationStatus, current.Application, current.Address is not null);
        UpdateButtons();
    }

    private static void SetStatusLabel(Label label, string value, bool positive)
    {
        label.Text = value;
        label.ForeColor = positive ? Green : Muted;
    }

    private void UpdateButtons()
    {
        start.Enabled = !busy;
        open.Enabled = !busy && status.Address is not null;
        logs.Enabled = !busy && status.Docker == "Ready";
        stop.Enabled = logs.Enabled && status.Application is not ("Not started" or "Stopped");
        aiSettings.Enabled = !busy;
    }

    private void SetMessage(string text, bool error = false)
    {
        message.Text = text;
        message.ForeColor = error ? Red : Muted;
    }

    private async Task RefreshAsync()
    {
        if (busy || refreshing)
        {
            return;
        }

        refreshing = true;
        var revision = operation;
        try
        {
            var current = await workspace.InspectAsync(lifetime.Token);
            if (revision == operation && !IsDisposed)
            {
                SetStatus(current);
            }
        }
        catch (OperationCanceledException) when (lifetime.IsCancellationRequested) { }
        catch (Exception exception) when (exception is InvalidOperationException or Win32Exception or IOException)
        {
            if (revision == operation && !IsDisposed)
            {
                SetStatus(new("Check Docker Desktop", "Unknown", "Unavailable", null));
            }
        }
        finally
        {
            refreshing = false;
        }
    }

    private async Task RunAsync(Func<Task> action)
    {
        if (busy)
        {
            return;
        }

        operation++;
        busy = true;
        UpdateButtons();
        try
        {
            await action();
        }
        catch (OperationCanceledException) when (lifetime.IsCancellationRequested) { }
        catch (InvalidOperationException exception) when (!IsDisposed)
        {
            SetMessage(exception.Message, error: true);
        }
        catch (Exception exception) when (!IsDisposed && exception is Win32Exception or IOException)
        {
            SetMessage("Windows could not complete the operation. Check Docker Desktop or your default browser and try again.", error: true);
        }
        finally
        {
            busy = false;
            if (!IsDisposed)
            {
                UpdateButtons();
                await RefreshAsync();
            }
        }
    }

    private async Task StartAsync()
    {
        var address = await workspace.StartAsync(text => SetMessage(text), OfferDocker, lifetime.Token);
        SetStatus(new("Ready", "Healthy", "Running", address));
        SetMessage("Reconcile Engine is running.");
        OpenBrowser(address);
    }

    private async Task OpenAsync()
    {
        SetMessage("Checking application readiness");
        var current = await workspace.InspectAsync(lifetime.Token);
        SetStatus(current);
        var address = current.Address
            ?? throw new InvalidOperationException("The workspace is unavailable. Start the application or check View Logs.");
        SetMessage("Reconcile Engine is running.");
        OpenBrowser(address);
    }

    private async Task StopAsync()
    {
        SetMessage("Stopping application services");
        await workspace.StopAsync(lifetime.Token);
        SetStatus(new("Ready", "Stopped", "Stopped", null));
        SetMessage("Services stopped. The workspace database is saved.");
    }

    private async Task ConfigureAiAsync()
    {
        var current = await workspace.ReadAiSettingsAsync(lifetime.Token);
        using var dialog = new AiSettingsForm(current);
        if (dialog.ShowDialog(this) == DialogResult.OK && dialog.Settings is { } settings)
        {
            SetMessage(await workspace.SaveAiSettingsAsync(settings, current, text => SetMessage(text), lifetime.Token));
        }
    }

    private async Task ViewLogsAsync()
    {
        SetMessage("Reading application logs");
        var content = await workspace.LogsAsync(lifetime.Token);
        using var viewer = new Form
        {
            Text = "Reconcile Engine Logs",
            StartPosition = FormStartPosition.CenterParent,
            ClientSize = new Size(800, 465),
            ShowInTaskbar = false,
        };
        viewer.Controls.Add(new TextBox
        {
            Dock = DockStyle.Fill,
            Multiline = true,
            ReadOnly = true,
            WordWrap = false,
            ScrollBars = ScrollBars.Both,
            Font = new Font("Consolas", 10F),
            Text = content.ReplaceLineEndings(),
        });
        viewer.ShowDialog(this);
        SetMessage("Logs can contain local workspace information.");
    }

    private bool OfferDocker()
    {
        var desktop = DockerCommand.FindDesktop();
        var prompt = desktop is not null
            ? "The Linux engine is unavailable. Start Docker Desktop and wait for it to become ready?"
            : "Start Docker Desktop from the Windows Start menu in Linux containers mode. Wait here for it to become ready?";
        if (MessageBox.Show(this, prompt, "Docker Desktop", MessageBoxButtons.OKCancel, MessageBoxIcon.Information)
            != DialogResult.OK)
        {
            return false;
        }

        if (desktop is not null)
        {
            Process.Start(new ProcessStartInfo(desktop) { UseShellExecute = true })?.Dispose();
        }

        return true;
    }

    private static void OpenBrowser(Uri address) =>
        Process.Start(new ProcessStartInfo(address.AbsoluteUri) { UseShellExecute = true })?.Dispose();
}
