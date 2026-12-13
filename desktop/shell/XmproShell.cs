using System;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Net;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

[assembly: AssemblyTitle("XMPro 听书")]
[assembly: AssemblyProduct("XMPro 听书")]
[assembly: AssemblyDescription("XMPro 桌面版")]

static class Program
{
    internal const string ShowEventName = "Local\\XMProDesktopShowWindow";

    [STAThread]
    static void Main(string[] args)
    {
        bool createdNew;
        using (var mutex = new Mutex(true, "Local\\XMProDesktopShellMutex", out createdNew))
        {
            if (!createdNew)
            {
                try
                {
                    using (var ev = EventWaitHandle.OpenExisting(ShowEventName))
                    {
                        ev.Set();
                    }
                }
                catch { }
                return;
            }

            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            string url = args.Length > 0 ? args[0] : "http://127.0.0.1:18923";
            Application.Run(new XmproForm(url));
        }
    }
}

sealed class XmproForm : Form
{
    private readonly string _url;
    private readonly WebView2 _webView;
    private readonly NotifyIcon _trayIcon;
    private readonly EventWaitHandle _showEvent;
    private bool _allowExit;
    private bool _hintShown;

    public XmproForm(string url)
    {
        _url = url.TrimEnd('/');
        Text = "XMPro 桌面版";
        Width = 1180;
        Height = 760;
        MinimumSize = new Size(860, 560);
        StartPosition = FormStartPosition.CenterScreen;
        Icon = CreateAppIcon();

        _webView = new WebView2 { Dock = DockStyle.Fill };
        Controls.Add(_webView);

        var menu = new ContextMenuStrip();
        menu.Items.Add("打开 XMPro", null, (s, e) => RestoreWindow());
        menu.Items.Add("在默认浏览器中打开", null, (s, e) =>
        {
            try { Process.Start(new ProcessStartInfo(_url) { UseShellExecute = true }); } catch { }
        });
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("退出 XMPro", null, (s, e) => ExitCompletely());

        _trayIcon = new NotifyIcon
        {
            Icon = Icon,
            Text = "XMPro 桌面版",
            ContextMenuStrip = menu,
            Visible = true,
        };
        _trayIcon.MouseClick += (s, e) =>
        {
            if (e.Button == MouseButtons.Left) RestoreWindow();
        };
        _trayIcon.DoubleClick += (s, e) => RestoreWindow();

        Load += async (s, e) => await InitWebViewAsync();
        FormClosing += OnFormClosing;

        _showEvent = new EventWaitHandle(false, EventResetMode.AutoReset, Program.ShowEventName);
        ThreadPool.RegisterWaitForSingleObject(_showEvent, (state, timedOut) =>
        {
            if (!_allowExit && IsHandleCreated)
            {
                try { BeginInvoke((Action)RestoreWindow); } catch { }
            }
        }, null, -1, false);
    }

    private async Task InitWebViewAsync()
    {
        try
        {
            string userData = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "XMProDesktop",
                "webview2");
            var options = new CoreWebView2EnvironmentOptions(
                "--disable-extensions " +
                "--disable-background-networking " +
                "--disable-sync " +
                "--disable-component-update " +
                "--renderer-process-limit=1 " +
                "--disable-site-isolation-trials " +
                "--disk-cache-size=16777216 " +
                "--media-cache-size=16777216 " +
                "--disable-features=Translate,BackForwardCache,MediaRouter,OptimizationHints,AutofillServerCommunication,InterestFeedContentSuggestions,PaintHolding"
            );
            var env = await CoreWebView2Environment.CreateAsync(null, userData, options);
            await _webView.EnsureCoreWebView2Async(env);
            _webView.CoreWebView2.Settings.AreDefaultContextMenusEnabled = true;
            _webView.CoreWebView2.Settings.AreDevToolsEnabled = false;
            _webView.CoreWebView2.Settings.IsStatusBarEnabled = false;
            _webView.CoreWebView2.DocumentTitleChanged += (s, e) =>
            {
                string title = _webView.CoreWebView2.DocumentTitle;
                if (!string.IsNullOrWhiteSpace(title)) Text = title;
            };
            _webView.CoreWebView2.WindowCloseRequested += (s, e) =>
            {
                _allowExit = true;
                ExitCompletely();
            };
            _webView.Source = new Uri(_url);
        }
        catch (Exception ex)
        {
            MessageBox.Show("初始化 WebView2 窗口失败: " + ex.Message, "XMPro 桌面版", MessageBoxButtons.OK, MessageBoxIcon.Error);
            ExitCompletely();
        }
    }

    private void OnFormClosing(object sender, FormClosingEventArgs e)
    {
        if (!_allowExit && e.CloseReason == CloseReason.UserClosing)
        {
            e.Cancel = true;
            Hide();
            try
            {
                if (_webView.CoreWebView2 != null)
                {
                    _webView.CoreWebView2.MemoryUsageTargetLevel = CoreWebView2MemoryUsageTargetLevel.Low;
                }
            }
            catch { }
            if (!_hintShown)
            {
                _hintShown = true;
                _trayIcon.ShowBalloonTip(2000, "XMPro 仍在后台运行", "已最小化到系统托盘，点击托盘图标可恢复窗口。", ToolTipIcon.Info);
            }
        }
    }

    private void RestoreWindow()
    {
        try
        {
            if (_webView.CoreWebView2 != null)
            {
                _webView.CoreWebView2.MemoryUsageTargetLevel = CoreWebView2MemoryUsageTargetLevel.Normal;
            }
        }
        catch { }
        if (!Visible) Show();
        if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
        Activate();
        BeginInvoke((Action)(() =>
        {
            try
            {
                _webView.Visible = false;
                _webView.Visible = true;
                _webView.PerformLayout();
                _webView.Invalidate(true);
                _webView.Update();
                if (_webView.CoreWebView2 != null)
                {
                    _webView.CoreWebView2.ExecuteScriptAsync("window.dispatchEvent(new Event('resize'));");
                }
            }
            catch { }
        }));
    }

    private void ExitCompletely()
    {
        _allowExit = true;
        _trayIcon.Visible = false;
        _trayIcon.Dispose();
        Task.Run(() =>
        {
            try
            {
                var req = (HttpWebRequest)WebRequest.Create(_url + "/api/shutdown");
                req.Method = "POST";
                req.Timeout = 1500;
                req.ContentLength = 0;
                using (req.GetResponse()) { }
            }
            catch { }
        });
        Application.Exit();
    }

    private static Icon CreateAppIcon()
    {
        try
        {
            string exeDir = AppDomain.CurrentDomain.BaseDirectory;
            string[] candidates = new[]
            {
                Path.GetFullPath(Path.Combine(exeDir, "..", "xmpro.ico")),
                Path.GetFullPath(Path.Combine(exeDir, "..", "..", "..", "..", "xmpro.ico")),
            };
            foreach (string icoPath in candidates)
            {
                if (File.Exists(icoPath)) return new Icon(icoPath);
            }
            var assoc = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
            if (assoc != null) return assoc;
        }
        catch { }
        using (var bmp = new Bitmap(32, 32))
        using (var g = Graphics.FromImage(bmp))
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            using (var bg = new SolidBrush(Color.FromArgb(0xE5, 0x73, 0x73)))
            using (var path = RoundedRect(new Rectangle(1, 1, 30, 30), 8))
            {
                g.FillPath(bg, path);
            }
            using (var font = new Font("Segoe UI", 11f, FontStyle.Bold, GraphicsUnit.Pixel))
            using (var sf = new StringFormat { Alignment = StringAlignment.Center, LineAlignment = StringAlignment.Center })
            {
                g.DrawString("XM", font, Brushes.White, new RectangleF(0, 1, 32, 31), sf);
            }
            IntPtr hIcon = bmp.GetHicon();
            return Icon.FromHandle(hIcon);
        }
    }

    private static GraphicsPath RoundedRect(Rectangle bounds, int radius)
    {
        int d = radius * 2;
        var path = new GraphicsPath();
        path.AddArc(bounds.X, bounds.Y, d, d, 180, 90);
        path.AddArc(bounds.Right - d, bounds.Y, d, d, 270, 90);
        path.AddArc(bounds.Right - d, bounds.Bottom - d, d, d, 0, 90);
        path.AddArc(bounds.X, bounds.Bottom - d, d, d, 90, 90);
        path.CloseFigure();
        return path;
    }
}
