using System.Drawing;

namespace ReconcileEngine;

internal sealed class AiSettingsForm : Form
{
    private readonly AiSettings original;
    private readonly bool desktop;
    private readonly ComboBox mode = new() { DropDownStyle = ComboBoxStyle.DropDownList };
    private readonly ComboBox preset = new() { DropDownStyle = ComboBoxStyle.DropDownList };
    private readonly TextBox endpoint = new();
    private readonly TextBox model = new();
    private readonly TextBox apiKey = new() { UseSystemPasswordChar = true };
    private readonly Button test = new() { Text = "Test Connection", AutoSize = true };
    private readonly Button save = new() { Text = "Save", AutoSize = true };
    private readonly Label message = new() { Dock = DockStyle.Fill };
    private readonly CancellationTokenSource lifetime = new();

    public AiSettings? Settings { get; private set; }

    public AiSettingsForm(AiSettings original, bool desktop = false)
    {
        this.original = original;
        this.desktop = desktop;
        Text = desktop ? "Settings · Ask Clerklet" : "AI Settings";
        Font = new Font("Segoe UI", 10F);
        AutoScaleMode = AutoScaleMode.Dpi;
        StartPosition = FormStartPosition.CenterParent;
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = false;
        MinimizeBox = false;
        ShowInTaskbar = false;
        ClientSize = new Size(590, desktop ? 460 : 330);
        if (desktop)
        {
            test.Visible = false;
            Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
            BackColor = Color.FromArgb(247, 250, 244);
            ForeColor = Color.FromArgb(37, 77, 69);
        }

        mode.Items.AddRange(desktop
            ? ["Off", "Try a simulated suggestion offline", "Use AI when I ask"]
            : ["Disabled", "Offline mock", "Live"]);
        mode.SelectedIndex = original.Mode switch { "mock" => 1, "live" => 2, _ => 0 };
        preset.Items.AddRange(["Groq", "Custom"]);
        var defaultPreset = original.Endpoint.Length == 0 && original.Model.Length == 0 && original.ApiKey.Length == 0;
        var groq = original.Endpoint == AiSettings.GroqEndpoint && original.Model == AiSettings.GroqModel;
        preset.SelectedIndex = defaultPreset || groq ? 0 : 1;
        endpoint.Text = defaultPreset ? AiSettings.GroqEndpoint : original.Endpoint;
        model.Text = defaultPreset ? AiSettings.GroqModel : original.Model;
        apiKey.Text = original.ApiKey;

        var layout = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 2, RowCount = 8, Padding = new Padding(16) };
        layout.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 112));
        layout.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        AddField(layout, 0, desktop ? "Ask Clerklet" : "Advisory mode", mode);
        AddField(layout, 1, "Provider", preset);
        AddField(layout, 2, "Endpoint", endpoint);
        AddField(layout, 3, "Model", model);
        AddField(layout, 4, "API key", apiKey);

        var note = new Label
        {
            Text = "Live advisory sends candidate features to the provider. The key is saved in the local .env file.",
            Dock = DockStyle.Fill,
        };
        if (desktop)
        {
            note.Text = "AI can rank possible matches. You always decide. When you ask in Review, Groq or the provider at the address above receives match labels, evidence types, line counts and day gaps.\n\nEarlier runs (V3) can also send descriptions, customer names and purchase orders when you request AI on import. Check your provider’s fees and data retention terms first. Windows protects the saved key. Off removes it.";
        }
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, desktop ? 170 : 48));
        layout.Controls.Add(note, 0, 5);
        layout.SetColumnSpan(note, 2);
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        layout.Controls.Add(message, 0, 6);
        layout.SetColumnSpan(message, 2);

        var cancel = new Button { Text = "Cancel", AutoSize = true, DialogResult = DialogResult.Cancel };
        var actions = new FlowLayoutPanel { Dock = DockStyle.Fill, FlowDirection = FlowDirection.RightToLeft };
        actions.Controls.AddRange([cancel, save, test]);
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 38));
        layout.Controls.Add(actions, 0, 7);
        layout.SetColumnSpan(actions, 2);
        Controls.Add(layout);
        AcceptButton = save;
        CancelButton = cancel;

        mode.SelectedIndexChanged += (_, _) => UpdateFields();
        if (desktop) endpoint.TextChanged += (_, _) => apiKey.Clear();
        preset.SelectedIndexChanged += (_, _) =>
        {
            endpoint.Text = preset.SelectedIndex == 0 ? AiSettings.GroqEndpoint : "";
            model.Text = preset.SelectedIndex == 0 ? AiSettings.GroqModel : "";
            apiKey.Clear();
            UpdateFields();
        };
        test.Click += async (_, _) => await TestAsync();
        save.Click += (_, _) => Save();
        FormClosed += (_, _) => lifetime.Cancel();
        UpdateFields();
    }

    private static void AddField(TableLayoutPanel layout, int row, string label, Control field)
    {
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 33));
        layout.Controls.Add(new Label { Text = label, Dock = DockStyle.Fill, TextAlign = ContentAlignment.MiddleLeft }, 0, row);
        field.AccessibleName = label;
        field.Dock = DockStyle.Fill;
        layout.Controls.Add(field, 1, row);
    }

    private void UpdateFields(bool testing = false)
    {
        mode.Enabled = save.Enabled = !testing;
        preset.Enabled = apiKey.Enabled = test.Enabled = !testing && mode.SelectedIndex != 1
            && (!desktop || mode.SelectedIndex == 2);
        endpoint.ReadOnly = model.ReadOnly = preset.SelectedIndex == 0;
        endpoint.Enabled = model.Enabled = preset.Enabled;
    }

    private AiSettings ReadFields() => new(
        mode.SelectedIndex switch { 1 => "mock", 2 => "live", _ => "off" },
        endpoint.Text.Trim(), model.Text.Trim(), apiKey.Text.Trim(), original.Timeout);

    private async Task TestAsync()
    {
        UpdateFields(testing: true);
        message.Text = "Testing a synthetic completion from Windows...";
        using var http = new HttpClient(new HttpClientHandler { UseProxy = false, AllowAutoRedirect = false })
        {
            MaxResponseContentBufferSize = 2_000_000,
        };
        try
        {
            await AiConnection.TestAsync(http, ReadFields(), lifetime.Token);
            message.Text = "Connection succeeded. The provider returned a structured completion.";
        }
        catch (InvalidOperationException exception)
        {
            message.Text = exception.Message;
        }
        catch (OperationCanceledException) when (lifetime.IsCancellationRequested) { }
        finally
        {
            if (!IsDisposed)
            {
                UpdateFields();
            }
        }
    }

    private void Save()
    {
        try
        {
            var settings = ReadFields();
            if (settings.Mode == "live")
            {
                settings.ValidateLive();
            }
            else if (settings.Endpoint == AiSettings.GroqEndpoint && settings.Model == AiSettings.GroqModel
                && settings.ApiKey.Length == 0 && original.Endpoint.Length == 0 && original.Model.Length == 0)
            {
                // Merely opening the dialog does not opt in to the displayed preset.
                settings = new(settings.Mode, "", "", "", original.Timeout);
            }

            Settings = settings;
            DialogResult = DialogResult.OK;
        }
        catch (InvalidOperationException exception)
        {
            message.Text = exception.Message;
        }
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            lifetime.Dispose();
        }

        base.Dispose(disposing);
    }
}
