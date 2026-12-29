namespace ReconcileEngine;

internal static class Program
{
    [STAThread]
    private static void Main()
    {
        ApplicationConfiguration.Initialize();
        using var instance = new Mutex(true, @"Local\ReconcileEngine.Launcher", out var firstInstance);
        if (!firstInstance)
        {
            MessageBox.Show("Reconcile Engine Launcher is already open.", "Reconcile Engine",
                MessageBoxButtons.OK, MessageBoxIcon.Information);
            return;
        }

        using var http = new HttpClient(new HttpClientHandler { UseProxy = false, AllowAutoRedirect = false })
        {
            Timeout = TimeSpan.FromSeconds(4),
        };
        var directory = AppContext.BaseDirectory;
        using var form = new LauncherForm(new Workspace(directory, new DockerCommand(directory), http));
        Application.Run(form);
    }
}
