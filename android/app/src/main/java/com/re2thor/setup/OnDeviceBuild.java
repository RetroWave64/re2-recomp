package com.re2thor.setup;

import android.app.ActivityManager;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.util.Log;

import com.re2thor.game.BuildConfig;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The public APK (BuildConfig.ON_DEVICE) holds no game code: this makes the game on the phone from
 * the user's own LeonU.exe and ClaireU.exe, as tools/lift.py and tools/build_android.sh do on the
 * PC. pcrecomp's lifter (on the bundled Python) turns an exe into C, the bundled clang compiles
 * it, and lld links it with the runtime (compiled ahead, in the APK) into files/game/libleon.so
 * or libclaire.so, which GameActivity loads. A few minutes each on the AYN Thor; done once per
 * exe and toolchain.
 *
 * The programs are in the APK as lib*.so (nativeLibraryDir, where apps may run programs); the
 * rest of the toolchain is assets/toolchain.zip, unpacked into files/toolchain.
 */
final class OnDeviceBuild {
    private static final String TAG = "re2build";

    interface Progress {
        void step(String text);
        void fraction(double f);
    }

    private OnDeviceBuild() {}

    /** Leon's game (libleon.so) or Claire's (libclaire.so), each from its own exe. */
    enum Game {
        LEON("LeonU.exe", "leon", "Leon's game", "re2/leon_seeds.txt"),
        CLAIRE("ClaireU.exe", "claire", "Claire's game", "re2/claire_seeds.txt");

        final String exe, lib, shown, seeds;

        Game(String exe, String lib, String shown, String seeds) {
            this.exe = exe; this.lib = lib; this.shown = shown; this.seeds = seeds;
        }

        String marker() { return "built-" + lib + ".txt"; }
        String log() { return lib + "build.log"; }
        String sha() { return this == LEON ? BuildConfig.LEON_EXE_SHA256 : BuildConfig.CLAIRE_EXE_SHA256; }

        static Game of(String exe) { return CLAIRE.exe.equals(exe) ? CLAIRE : LEON; }
    }

    static File library(Context c, Game g) { return new File(c.getFilesDir(), "game/lib" + g.lib + ".so"); }

    /** The game's library is there and was made from this build's exe with this toolchain. */
    static boolean ready(Context c, Game g) {
        File marker = new File(c.getFilesDir(), "game/" + g.marker());
        try {
            return library(c, g).isFile() && marker.isFile()
                    && new String(readFile(marker), StandardCharsets.UTF_8).trim().equals(stamp(c, g));
        } catch (IOException e) {
            return false;
        }
    }

    private static String stamp(Context c, Game g) throws IOException {
        return g.sha() + " " + toolchainVersion(c);
    }

    private static String toolchainVersion(Context c) throws IOException {
        try (InputStream in = c.getAssets().open("toolchain.version")) {
            return new String(readAll(in), StandardCharsets.UTF_8).trim();
        }
    }

    private static final int SPLIT = 500;     /* functions a C file: smaller files share the cores more evenly */

    /** What the compile line below makes from the C: part of the kept objects' stamp, so a change
     *  to the line (or to how the lifter splits its output) builds them again. */
    private static final String COMPILE = "c2 O2 split" + SPLIT;

    /** The game's objects, kept from its last build (files/game/obj-<lib>): the runtime is linked
     *  to them anew when only it has changed. They are made from the exe, the lifter and its
     *  seeds, the headers and the compiler, all in assets/game.version (tools/pack_ondevice.py). */
    private static File kept(Context c, Game g) { return new File(c.getFilesDir(), "game/obj-" + g.lib); }

    private static String objectStamp(Context c, Game g) {
        try (InputStream in = c.getAssets().open("game.version")) {
            return g.sha() + " " + new String(in.readAllBytes(), StandardCharsets.UTF_8).trim() + " " + COMPILE;
        } catch (IOException e) {
            return null;                          // an APK without it: never reuse
        }
    }

    /** The compiles for the games built together share this: as many at once as there are cores
     *  and memory for. */
    static ExecutorService compilePool(Context c) { return Executors.newFixedThreadPool(jobs(c)); }

    static void build(Context c, Game g, File exe, ExecutorService pool, Progress p) throws Exception {
        File files = c.getFilesDir();
        File tc = new File(files, "toolchain"), work = new File(files, "build-" + g.lib), game = new File(files, "game");
        String bin = c.getApplicationInfo().nativeLibraryDir;
        File log = new File(com.re2thor.game.GameFiles.dir(c), g.log());
        try (PrintWriter out = new PrintWriter(new FileOutputStream(log), true)) {
            long t0 = System.currentTimeMillis();
            p.step("Unpacking the build tools…");
            unpack(c, tc, f -> p.fraction(0.10 * f));
            out.println("toolchain " + toolchainVersion(c) + " ready in " + secs(t0));
            deleteTree(new File(files, "build"));  // the work folder of older versions
            deleteTree(work);
            game.mkdirs();

            Map<String, String> env = new java.util.HashMap<>();
            env.put("LD_LIBRARY_PATH", new File(tc, "lib").getPath());
            env.put("PYTHONHOME", new File(tc, "py").getPath());
            env.put("LIBCAPSTONE_PATH", new File(tc, "lib").getPath());
            env.put("HOME", files.getPath());
            env.put("TMPDIR", c.getCacheDir().getPath());

            File keep = kept(c, g), stampFile = new File(keep, "STAMP");
            String stamp = objectStamp(c, g);
            File[] have = keep.listFiles((d, n) -> n.endsWith(".o"));
            boolean reuse = stamp != null && stampFile.isFile() && have != null && have.length > 0
                    && new String(readFile(stampFile), StandardCharsets.UTF_8).trim().equals(stamp);
            if (reuse) {
                out.println("the game's objects are kept from its last build: linking only");
            } else {
                deleteTree(keep);
                File gen = new File(work, "gen/c"), obj = new File(work, "obj");
                gen.mkdirs();
                obj.mkdirs();

                // 1. the exe to C (pcrecomp's lifter, with the project's seeds)
                long t1 = System.currentTimeMillis();
                p.step("Translating " + g.exe + " to C…");
                List<String> lift = new ArrayList<>(Arrays.asList(bin + "/libexe_python.so", "-u", "-m", "tools",
                        exe.getPath(), "--all", "--split", String.valueOf(SPLIT), "--output", gen.getPath(),
                        "--pe-json", new File(work, "pe.json").getPath(),
                        "--functions-json", new File(work, "functions.json").getPath(),
                        "--stubs", new File(work, "import_stubs.c").getPath()));
                for (String s : new String(readFile(new File(tc, g.seeds)), StandardCharsets.UTF_8).split("\\s+"))
                    if (!s.isEmpty()) { lift.add("--seed"); lift.add(s); }
                AtomicInteger lines = new AtomicInteger();
                run(lift, new File(tc, "pcrecomp"), env, out, line -> p.fraction(0.10 + 0.30 * Math.min(1, lines.incrementAndGet() / 48.0)));
                out.println("lifted in " + secs(t1));

                // 2. compile, on the pool the games share (each compile takes up to ~900 MB)
                long t2 = System.currentTimeMillis();
                File[] srcs = gen.listFiles((d, n) -> n.endsWith(".c"));
                if (srcs == null || srcs.length == 0) throw new IOException("the lifter wrote no C files");
                Arrays.sort(srcs, (a, b) -> Long.compare(b.length(), a.length()));   // biggest first
                long total = 0;
                for (File f : srcs) total += f.length();
                p.step("Compiling " + g.shown + " (" + srcs.length + " parts)…");
                out.println("compiling " + srcs.length + " files with " + jobs(c) + " jobs (shared)");
                List<Future<?>> done = new ArrayList<>();
                long[] compiled = {0};
                final long all = total;
                for (File src : srcs) {
                    done.add(pool.submit(() -> {
                        String name = src.getName().replace(".c", ".o");
                        List<String> cc = new ArrayList<>(Arrays.asList(bin + "/libexe_clang.so",
                                "--target=aarch64-linux-android30", "-resource-dir", new File(tc, "clang").getPath(),
                                "-nostdlibinc", "-isystem", tc + "/sysroot/usr/include",
                                "-isystem", tc + "/sysroot/usr/include/aarch64-linux-android",
                                "-I" + tc + "/re2/inc/sdl2", "-I" + tc + "/re2/inc/sdl2cfg", "-I" + tc + "/re2/inc/sdl2/SDL2",
                                "-I" + tc + "/re2/inc/compat", "-I" + tc + "/re2/inc/recomp32", "-I" + tc + "/re2/inc/win32hle",
                                "-I" + gen, "-I" + tc + "/re2/inc/plmpeg",
                                "-fPIC", "-fno-strict-aliasing", "-fwrapv", "-w", "-DHLE_NO_METAL", "-O2",
                                "-include", "recomp_funcs.h", "-c", src.getPath(), "-o", new File(obj, name).getPath()));
                        run(cc, work, env, out, null);
                        synchronized (compiled) {
                            compiled[0] += src.length();
                            p.fraction(0.40 + 0.57 * compiled[0] / (double) all);
                        }
                        return null;
                    }));
                }
                try {
                    for (Future<?> f : done) f.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    for (Future<?> f : done) f.cancel(true);
                    throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
                }
                out.println("compiled in " + secs(t2));
                if (!obj.renameTo(keep)) throw new IOException("could not keep the game's objects");
                try (OutputStream o = new FileOutputStream(stampFile)) {
                    o.write(((stamp == null ? "none" : stamp) + "\n").getBytes(StandardCharsets.UTF_8));
                }
            }

            // 3. link with the runtime (the line clang's driver uses, run on lld)
            long t3 = System.currentTimeMillis();
            p.step("Linking " + g.shown + "…");
            String sys = tc + "/sysroot/lib", rt = tc + "/clang/lib/linux";
            File tmp = new File(game, "lib" + g.lib + ".so.tmp");
            List<String> ld = new ArrayList<>(Arrays.asList(bin + "/libexe_lld.so", "-flavor", "gnu",
                    "-EL", "--fix-cortex-a53-843419", "-z", "now", "-z", "relro", "-z", "max-page-size=16384",
                    "--use-android-relr-tags", "--pack-dyn-relocs=relr", "--hash-style=gnu", "--eh-frame-hdr",
                    "-m", "aarch64linux", "-shared", "--no-undefined", "-o", tmp.getPath(), sys + "/crtbegin_so.o"));
            File[] objs = keep.listFiles((d, n) -> n.endsWith(".o"));
            File[] rts = new File(tc, "re2/rt").listFiles((d, n) -> n.endsWith(".o"));
            if (objs == null || rts == null) throw new IOException("nothing to link");
            Arrays.sort(objs);
            Arrays.sort(rts);
            for (File f : objs) ld.add(f.getPath());
            for (File f : rts) ld.add(f.getPath());
            ld.addAll(Arrays.asList("-L" + bin, "-L" + sys, "-lSDL2", "-lGLESv3", "-lEGL", "-llog", "-landroid", "-lm",
                    rt + "/libclang_rt.builtins-aarch64-android.a", rt + "/aarch64/libunwind.a", "-ldl", "-lc",
                    rt + "/libclang_rt.builtins-aarch64-android.a", sys + "/crtend_so.o"));
            run(ld, work.isDirectory() ? work : game, env, out, null);
            if (!tmp.renameTo(library(c, g))) throw new IOException("could not put lib" + g.lib + ".so in place");
            try (OutputStream o = new FileOutputStream(new File(game, g.marker()))) {
                o.write((stamp(c, g) + "\n").getBytes(StandardCharsets.UTF_8));
            }
            out.println("linked in " + secs(t3) + ", " + library(c, g).length() + " bytes; all in " + secs(t0));
            p.fraction(1);
        } finally {
            deleteTree(work);                     // the C: not kept (the objects are, in files/game)
        }
    }

    /** As many compiles at once as there are cores and memory for (about 900 MB each, with room
     *  left for two lifts running alongside). */
    private static int jobs(Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        int byMem = (int) Math.max(1, (mi.availMem - (2560L << 20)) / (900L << 20));
        return Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), byMem));
    }

    private interface Lines { void line(String s); }

    /** Runs a program; its output goes to the build log; a failure throws with its last lines. */
    private static void run(List<String> cmd, File cwd, Map<String, String> env, PrintWriter log, Lines each)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(cwd).redirectErrorStream(true);
        pb.environment().putAll(env);
        Process pr = pb.start();
        ArrayDeque<String> last = new ArrayDeque<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(pr.getInputStream(), StandardCharsets.UTF_8))) {
            for (String s; (s = r.readLine()) != null; ) {
                synchronized (log) { log.println(s); }
                synchronized (last) {
                    if (last.size() == 8) last.removeFirst();
                    last.addLast(s);
                }
                if (each != null) each.line(s);
            }
        }
        int rc = pr.waitFor();
        if (rc != 0) {
            String what = new File(cmd.get(0)).getName().replace("libexe_", "").replace(".so", "");
            Log.w(TAG, what + " failed (" + rc + "): " + String.join(" | ", last));
            throw new IOException(what + " failed (exit " + rc + "): " + (last.isEmpty() ? "" : last.getLast()));
        }
    }

    private interface Frac { void f(double f); }

    /** assets/toolchain.zip into dir, unless the same version is there already. */
    private static synchronized void unpack(Context c, File dir, Frac f) throws IOException {
        String version = toolchainVersion(c);
        File mark = new File(dir, "VERSION");
        if (mark.isFile() && new String(readFile(mark), StandardCharsets.UTF_8).trim().equals(version)) { f.f(1); return; }
        File tmp = new File(dir.getPath() + ".tmp");
        deleteTree(tmp);
        deleteTree(dir);
        final long size = assetSize(c, "toolchain.zip");
        long[] read = {0};
        byte[] buf = new byte[1 << 16];
        try (InputStream raw = c.getAssets().open("toolchain.zip");
             ZipInputStream z = new ZipInputStream(new FilterInputStream(raw) {
                 @Override public int read(byte[] b, int o, int n) throws IOException {
                     int k = super.read(b, o, n);
                     if (k > 0) { read[0] += k; f.f(Math.min(1, read[0] / (double) size)); }
                     return k;
                 }
             })) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                File out = new File(tmp, e.getName());
                if (!out.getCanonicalPath().startsWith(tmp.getCanonicalPath() + File.separator)) throw new IOException("bad entry " + e.getName());
                if (e.isDirectory()) { out.mkdirs(); continue; }
                out.getParentFile().mkdirs();
                try (OutputStream o = new FileOutputStream(out)) {
                    for (int k; (k = z.read(buf)) > 0; ) o.write(buf, 0, k);
                }
            }
        }
        try (OutputStream o = new FileOutputStream(new File(tmp, "VERSION"))) { o.write((version + "\n").getBytes(StandardCharsets.UTF_8)); }
        if (!tmp.renameTo(dir)) throw new IOException("could not put the build tools in place");
    }

    private static long assetSize(Context c, String name) {
        try (AssetFileDescriptor fd = c.getAssets().openFd(name)) {
            return fd.getLength();
        } catch (IOException compressed) {                 // stored compressed in the APK: no length
            return 90L << 20;
        }
    }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    private static byte[] readFile(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return readAll(in);
        }
    }

    /** InputStream.readAllBytes() needs API 33; the app supports API 30+. */
    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[1 << 16];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static String secs(long t) { return (System.currentTimeMillis() - t) / 1000 + " s"; }
}
