using System;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Security.Principal;
using System.Threading;
using System.Windows.Forms;

namespace SwipeCastProSetup
{
    public class SetupForm : Form
    {
        private Label _stepLbl;
        private Label _subLbl;
        private ProgressBar _bar;
        private readonly string _destRoot;

        public SetupForm()
        {
            _destRoot = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "SwipeCastPro"
            );

            Text = "SwipeCast Pro — Instant PC Setup";
            FormBorderStyle = FormBorderStyle.FixedDialog;
            MaximizeBox = false;
            MinimizeBox = true;
            Size = new Size(480, 290);
            StartPosition = FormStartPosition.CenterScreen;
            BackColor = Color.FromArgb(14, 15, 22);
            ForeColor = Color.FromArgb(245, 246, 250);
            Font = new Font("Segoe UI", 9.5f);

            Paint += delegate(object sender, PaintEventArgs e)
            {
                Graphics g = e.Graphics;
                g.SmoothingMode = SmoothingMode.AntiAlias;
                using (LinearGradientBrush bg = new LinearGradientBrush(
                    ClientRectangle,
                    Color.FromArgb(24, 26, 36),
                    Color.FromArgb(12, 13, 18),
                    LinearGradientMode.Vertical))
                {
                    g.FillRectangle(bg, ClientRectangle);
                }
                using (LinearGradientBrush topGlow = new LinearGradientBrush(
                    new Rectangle(0, 0, ClientSize.Width, 68),
                    Color.FromArgb(65, 245, 158, 11),
                    Color.FromArgb(0, 56, 189, 248),
                    LinearGradientMode.Horizontal))
                {
                    g.FillRectangle(topGlow, 0, 0, ClientSize.Width, 68);
                }
            };

            Label title = new Label
            {
                Text = "SwipeCast Pro + OmniPad Pro",
                Font = new Font("Segoe UI", 16f, FontStyle.Bold),
                ForeColor = Color.White,
                BackColor = Color.Transparent,
                AutoSize = true,
                Location = new Point(26, 24)
            };

            Label badge = new Label
            {
                Text = "1-CLICK AUTO INSTALLER",
                Font = new Font("Segoe UI", 8.5f, FontStyle.Bold),
                ForeColor = Color.FromArgb(110, 231, 183),
                BackColor = Color.Transparent,
                AutoSize = true,
                Location = new Point(28, 58)
            };

            _stepLbl = new Label
            {
                Text = "Preparing SwipeCast Pro files...",
                Font = new Font("Segoe UI", 10.5f, FontStyle.Bold),
                ForeColor = Color.FromArgb(226, 232, 240),
                BackColor = Color.Transparent,
                AutoSize = true,
                Location = new Point(28, 108)
            };

            _subLbl = new Label
            {
                Text = "Destination: " + _destRoot,
                Font = new Font("Segoe UI", 8.5f),
                ForeColor = Color.FromArgb(148, 163, 184),
                BackColor = Color.Transparent,
                Size = new Size(415, 36),
                Location = new Point(28, 134)
            };

            _bar = new ProgressBar
            {
                Location = new Point(28, 178),
                Size = new Size(412, 22),
                Minimum = 0,
                Maximum = 100,
                Value = 12
            };

            Label footer = new Label
            {
                Text = "Desktop shortcuts + Auto-Connect will launch automatically.",
                Font = new Font("Segoe UI", 8.5f),
                ForeColor = Color.FromArgb(156, 163, 175),
                BackColor = Color.Transparent,
                AutoSize = true,
                Location = new Point(28, 216)
            };

            Controls.Add(title);
            Controls.Add(badge);
            Controls.Add(_stepLbl);
            Controls.Add(_subLbl);
            Controls.Add(_bar);
            Controls.Add(footer);

            Shown += delegate
            {
                Thread worker = new Thread(RunSetupWorker) { IsBackground = true };
                worker.Start();
            };
        }

        private void SetProgress(string step, string sub, int pct)
        {
            if (IsDisposed) return;
            try
            {
                BeginInvoke((MethodInvoker)delegate
                {
                    _stepLbl.Text = step;
                    _subLbl.Text = sub;
                    _bar.Value = Math.Max(0, Math.Min(100, pct));
                });
            }
            catch { }
        }

        private static string FindPython()
        {
            string userProf = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            string localApp = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            string[] candidates = new string[]
            {
                Path.Combine(userProf, "anaconda3", "python.exe"),
                Path.Combine(userProf, "miniconda3", "python.exe"),
                Path.Combine(localApp, "Programs", "Python", "Python313", "python.exe"),
                Path.Combine(localApp, "Programs", "Python", "Python312", "python.exe"),
                Path.Combine(localApp, "Programs", "Python", "Python311", "python.exe"),
                Path.Combine(localApp, "Programs", "Python", "Python310", "python.exe")
            };
            for (int i = 0; i < candidates.Length; i++)
            {
                if (File.Exists(candidates[i])) return candidates[i];
            }
            string pathEnv = Environment.GetEnvironmentVariable("PATH") ?? "";
            string[] dirs = pathEnv.Split(';');
            for (int i = 0; i < dirs.Length; i++)
            {
                string d = dirs[i].Trim();
                if (string.IsNullOrEmpty(d)) continue;
                try
                {
                    string p = Path.Combine(d, "python.exe");
                    if (File.Exists(p)) return p;
                }
                catch { }
            }
            return null;
        }

        private static void EnsureShortcuts(string swipeDir, string omniDir)
        {
            string desktop = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
            string startMenu = Environment.GetFolderPath(Environment.SpecialFolder.Programs);
            string targetExe = Path.Combine(swipeDir, "SwipeCastPro.exe");
            string iconPath = Path.Combine(swipeDir, "assets", "swipecast.ico");
            string omniBat = Path.Combine(omniDir, "Start_OmniPad_Admin.bat");

            string psScript =
                "$w = New-Object -ComObject WScript.Shell; " +
                "$s1 = $w.CreateShortcut('" + Path.Combine(desktop, "SwipeCast Pro.lnk").Replace("'", "''") + "'); " +
                "$s1.TargetPath = '" + targetExe.Replace("'", "''") + "'; " +
                "$s1.WorkingDirectory = '" + swipeDir.Replace("'", "''") + "'; " +
                (File.Exists(iconPath) ? "$s1.IconLocation = '" + iconPath.Replace("'", "''") + "'; " : "") +
                "$s1.Save(); " +
                "$m1 = $w.CreateShortcut('" + Path.Combine(startMenu, "SwipeCast Pro.lnk").Replace("'", "''") + "'); " +
                "$m1.TargetPath = '" + targetExe.Replace("'", "''") + "'; " +
                "$m1.WorkingDirectory = '" + swipeDir.Replace("'", "''") + "'; " +
                (File.Exists(iconPath) ? "$m1.IconLocation = '" + iconPath.Replace("'", "''") + "'; " : "") +
                "$m1.Save(); " +
                (File.Exists(omniBat)
                    ? "$s2 = $w.CreateShortcut('" + Path.Combine(desktop, "OmniPad Pro.lnk").Replace("'", "''") + "'); " +
                      "$s2.TargetPath = '" + omniBat.Replace("'", "''") + "'; " +
                      "$s2.WorkingDirectory = '" + omniDir.Replace("'", "''") + "'; " +
                      "$s2.IconLocation = 'C:\\Windows\\System32\\imageres.dll,109'; " +
                      "$s2.Save();"
                    : "");

            ProcessStartInfo psi = new ProcessStartInfo("powershell.exe", "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -Command \"" + psScript.Replace("\"", "\\\"") + "\"")
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                WindowStyle = ProcessWindowStyle.Hidden
            };
            using (Process p = Process.Start(psi))
            {
                if (p != null) p.WaitForExit(10000);
            }
        }

        private static bool IsAdmin()
        {
            try
            {
                WindowsIdentity id = WindowsIdentity.GetCurrent();
                WindowsPrincipal pr = new WindowsPrincipal(id);
                return pr.IsInRole(WindowsBuiltInRole.Administrator);
            }
            catch { return false; }
        }

        private static void TryAddFirewallRules()
        {
            if (!IsAdmin()) return;
            try
            {
                string cmd = "netsh advfirewall firewall delete rule name=\"SwipeCastPro\" >nul 2>&1 & " +
                             "netsh advfirewall firewall add rule name=\"SwipeCastPro\" dir=in action=allow protocol=TCP localport=8899-8901,50505 profile=any >nul 2>&1 & " +
                             "netsh advfirewall firewall add rule name=\"SwipeCastPro\" dir=in action=allow protocol=UDP localport=8897,8898,50505 profile=any >nul 2>&1";
                ProcessStartInfo psi = new ProcessStartInfo("cmd.exe", "/c " + cmd)
                {
                    UseShellExecute = false,
                    CreateNoWindow = true,
                    WindowStyle = ProcessWindowStyle.Hidden
                };
                using (Process p = Process.Start(psi))
                {
                    if (p != null) p.WaitForExit(5000);
                }
            }
            catch { }
        }

        private void RunSetupWorker()
        {
            try
            {
                SetProgress("Extracting SwipeCast Pro + OmniPad Pro...", "Unpacking embedded bundle to " + _destRoot, 22);
                Directory.CreateDirectory(_destRoot);

                Assembly asm = Assembly.GetExecutingAssembly();
                using (Stream res = asm.GetManifestResourceStream("SwipeCastPro_PC.zip"))
                {
                    if (res == null) throw new Exception("Embedded SwipeCastPro_PC.zip resource missing.");
                    using (ZipArchive za = new ZipArchive(res, ZipArchiveMode.Read))
                    {
                        int count = Math.Max(1, za.Entries.Count);
                        int idx = 0;
                        for (int i = 0; i < za.Entries.Count; i++)
                        {
                            ZipArchiveEntry entry = za.Entries[i];
                            idx++;
                            string outPath = Path.GetFullPath(Path.Combine(_destRoot, entry.FullName));
                            if (!outPath.StartsWith(_destRoot, StringComparison.OrdinalIgnoreCase)) continue;
                            if (string.IsNullOrEmpty(entry.Name))
                            {
                                Directory.CreateDirectory(outPath);
                                continue;
                            }
                            string dir = Path.GetDirectoryName(outPath);
                            if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
                            try
                            {
                                using (Stream src = entry.Open())
                                using (FileStream dst = File.Create(outPath))
                                {
                                    src.CopyTo(dst);
                                }
                            }
                            catch { }
                            int pct = 22 + (idx * 38) / count;
                            if (idx % 3 == 0 || idx == count)
                            {
                                SetProgress("Installing files...", entry.FullName, pct);
                            }
                        }
                    }
                }

                string swipeDir = Path.Combine(_destRoot, "swipecast-pro");
                string omniDir = Path.Combine(_destRoot, "omnipad-pro");

                SetProgress("Checking Python & Glassmorphic UI packages...", "Checking PySide6, aiohttp, qrcode, pillow...", 65);
                string py = FindPython();
                if (!string.IsNullOrEmpty(py))
                {
                    try
                    {
                        ProcessStartInfo chk = new ProcessStartInfo(py, "-c \"import PySide6, aiohttp, qrcode, PIL\"")
                        {
                            UseShellExecute = false,
                            CreateNoWindow = true,
                            WindowStyle = ProcessWindowStyle.Hidden
                        };
                        bool hasPkgs = false;
                        using (Process p = Process.Start(chk))
                        {
                            if (p != null && p.WaitForExit(6000) && p.ExitCode == 0) hasPkgs = true;
                        }
                        if (!hasPkgs)
                        {
                            SetProgress("Installing PySide6 Glassmorphic UI packages...", "One-time setup (skipped cleanly if offline)...", 72);
                            ProcessStartInfo pip = new ProcessStartInfo(py, "-m pip install --quiet --disable-pip-version-check PySide6 aiohttp qrcode pillow psutil")
                            {
                                UseShellExecute = false,
                                CreateNoWindow = true,
                                WindowStyle = ProcessWindowStyle.Hidden
                            };
                            using (Process p = Process.Start(pip))
                            {
                                if (p != null) p.WaitForExit(65000);
                            }
                        }
                    }
                    catch { }
                }

                SetProgress("Configuring Firewall & Desktop Shortcuts...", "Creating SwipeCast Pro & OmniPad Pro shortcuts...", 86);
                TryAddFirewallRules();
                EnsureShortcuts(swipeDir, omniDir);

                SetProgress("Launching SwipeCast Pro...", "Auto-connecting to your phone!", 100);
                string launcherExe = Path.Combine(swipeDir, "SwipeCastPro.exe");
                if (File.Exists(launcherExe))
                {
                    Process.Start(new ProcessStartInfo(launcherExe)
                    {
                        WorkingDirectory = swipeDir,
                        UseShellExecute = true
                    });
                }

                Thread.Sleep(1100);
                BeginInvoke((MethodInvoker)delegate { Close(); });
            }
            catch (Exception ex)
            {
                BeginInvoke((MethodInvoker)delegate
                {
                    MessageBox.Show("Setup encountered an error: " + ex.Message, "SwipeCast Pro Setup", MessageBoxButtons.OK, MessageBoxIcon.Error);
                    Close();
                });
            }
        }
    }

    internal static class Program
    {
        [STAThread]
        private static void Main()
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new SetupForm());
        }
    }
}
