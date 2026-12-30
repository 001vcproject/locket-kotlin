#if !WINDOWS
using Avalonia;
using Avalonia.Controls;
using Avalonia.Headless;
using Avalonia.Media;
using Avalonia.Threading;
using Locket.Core;

namespace Locket.Ui;

/// <summary>Dev-only (Linux) headless rendering of the real UI with fake data.
/// Not compiled into the shipped Windows build.</summary>
public static class Screenshot
{
    public static int Run(string[] args)
    {
        var outDir = args.SkipWhile(a => a != "--screenshot").Skip(1).FirstOrDefault()
                     ?? "windows/screenshots";
        Directory.CreateDirectory(outDir);
        AppBuilder.Configure<App>()
            .UseSkia()
            .UseHeadless(new AvaloniaHeadlessPlatformOptions { UseHeadlessDrawing = false })
            .With(new FontManagerOptions { DefaultFamilyName = "avares://Locket/Assets/Fonts#Vazirmatn" })
            .SetupWithoutStarting();

        var controller = new AppController();
        controller.LoadFakeData();
        var window = new MainWindow(controller, fakeMode: true)
        {
            Width = 1240,
            Height = 820
        };
        window.Show();

        void Capture(string section, string name)
        {
            window.ShowSection(section);
            for (var i = 0; i < 25; i++)
            {
                Dispatcher.UIThread.RunJobs();
                Thread.Sleep(30);
            }
            Dispatcher.UIThread.RunJobs();
            var frame = window.CaptureRenderedFrame();
            if (frame is not null)
            {
                var path = Path.Combine(outDir, name);
                frame.Save(path);
                Console.WriteLine($"saved {path} {frame.PixelSize}");
            }
            else
            {
                Console.WriteLine($"FAILED capture {name}");
            }
        }

        Capture("home", "01-home.png");
        Capture("accounting", "02-accounting.png");
        Capture("notebook", "03-notebook.png");
        Capture("vault", "04-vault.png");
        Capture("settings", "05-settings.png");
        window.Close();
        return 0;
    }
}
#endif
