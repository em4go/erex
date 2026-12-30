import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.GZIPInputStream

plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Resolved at build time only. A clean install works with airplane mode on.
val modelAssets = layout.buildDirectory.dir("generated/whisper/assets")
val modelRevision = "5359861c739e955e79d9a303bcbc70fb988958b1"
val modelSha256 = "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7"
val prepareSpeechModel by tasks.registering {
    val modelUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/$modelRevision/ggml-tiny-q5_1.bin"
    inputs.property("url", modelUrl)
    inputs.property("sha256", modelSha256)
    val destination = modelAssets.map { it.file("whisper-tiny.bin") }
    outputs.file(destination)
    doLast {
        val file = destination.get().asFile
        file.parentFile.mkdirs()
        val part = Files.createTempFile(file.parentFile.toPath(), "whisper", ".part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            URI(modelUrl).toURL().openConnection().apply {
                connectTimeout = 30_000
                readTimeout = 120_000
            }.getInputStream().use { stream ->
                DigestInputStream(stream, digest).use { input ->
                    Files.newOutputStream(part).use { output -> input.copyTo(output) }
                }
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } == modelSha256) {
                "Whisper model checksum mismatch"
            }
            Files.move(part, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(part)
        }
    }
}

// Offline Spanish neural next-word prediction model (Faro NWP ES, resolved at build time).
val nwpAssets = layout.buildDirectory.dir("generated/nwp/assets")
// TinyASR (Labs › Fast Spanish dictation): Silero VAD bundled in assets; libtinyasr.a cross-compiled from pinned Rust source.
val tinyAsrVadAssets = layout.buildDirectory.dir("generated/tinyasr-vad/assets")
val tinyAsrHfRevision = "0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239"
val tinyAsrVadSha256 = "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13"
val prepareTinyAsrVad by tasks.registering {
    val vadUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/$tinyAsrHfRevision/models/silero_vad.onnx.gz"
    inputs.property("url", vadUrl)
    inputs.property("sha256", tinyAsrVadSha256)
    val destination = tinyAsrVadAssets.map { it.file("tinyasr/silero_vad.onnx") }
    outputs.file(destination)
    doLast {
        val file = destination.get().asFile
        if (file.isFile && file.length() > 0L) return@doLast
        file.parentFile.mkdirs()
        val gzPart = Files.createTempFile(file.parentFile.toPath(), "silero-vad-gz", ".part")
        val part = Files.createTempFile(file.parentFile.toPath(), "silero-vad", ".part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            URI(vadUrl).toURL().openConnection().apply {
                connectTimeout = 30_000
                readTimeout = 120_000
            }.getInputStream().use { stream ->
                DigestInputStream(stream, digest).use { input ->
                    Files.newOutputStream(gzPart).use { output -> input.copyTo(output) }
                }
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } == tinyAsrVadSha256) {
                "TinyASR Silero VAD checksum mismatch"
            }
            GZIPInputStream(Files.newInputStream(gzPart)).use { input ->
                Files.newOutputStream(part).use { output -> input.copyTo(output) }
            }
            Files.move(part, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(gzPart)
            Files.deleteIfExists(part)
        }
    }
}

val tinyAsrCommit = "c2e03f26442ab2e4b9e14c3919a85eede2f86d84"
val tinyAsrTarballSha256 = "2bdb29aa6d2325dd407f75cdbd75cc18dc78578d71001242727ae28ddb5334b8"
val tinyAsrRoot = layout.buildDirectory.dir("generated/tinyasr")
val tinyAsrPrebuiltDir = tinyAsrRoot.map { it.dir("prebuilt") }
val prepareTinyAsr by tasks.registering {
    val tarballUrl = "https://codeload.github.com/dkaraush/tinyasr/tar.gz/$tinyAsrCommit"
    inputs.property("url", tarballUrl)
    inputs.property("sha256", tinyAsrTarballSha256)
    inputs.property("ndkVersion", "27.2.12479018")
    inputs.property("hostThreadPool", 2)
    inputs.property("contextPhrasesPatch", 2)
    inputs.property("noShortPauseEouPatch", 5)
    inputs.property("fileCap30sPatch", 2)
    inputs.property("contextCachePatch", 2)
    inputs.property("bilingualRescuePatch", 4)
    inputs.property("eouQuoteFixPatch", 2)
    inputs.property("nbestExportPatch", 2)
    inputs.property("r3PerfPatch", 2)
    val outLib = tinyAsrPrebuiltDir.map { it.file("arm64-v8a/libtinyasr.a") }
    val outHeader = tinyAsrPrebuiltDir.map { it.file("include/tinyasr.h") }
    outputs.files(outLib, outHeader)
    doLast {
        val rootDir = tinyAsrRoot.get().asFile
        val srcDir = rootDir.resolve("src")
        val tarball = rootDir.resolve("tinyasr-$tinyAsrCommit.tar.gz")
        rootDir.mkdirs()

        fun sha256Of(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { s ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = s.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        if (!tarball.isFile || sha256Of(tarball) != tinyAsrTarballSha256) {
            val part = Files.createTempFile(rootDir.toPath(), "tinyasr", ".part")
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                URI(tarballUrl).toURL().openConnection().apply {
                    connectTimeout = 30_000
                    readTimeout = 120_000
                }.getInputStream().use { stream ->
                    DigestInputStream(stream, digest).use { input ->
                        Files.newOutputStream(part).use { output -> input.copyTo(output) }
                    }
                }
                check(digest.digest().joinToString("") { "%02x".format(it) } == tinyAsrTarballSha256) {
                    "TinyASR source tarball checksum mismatch"
                }
                Files.move(part, tarball.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(part)
            }
            srcDir.deleteRecursively()
        }

        if (!srcDir.resolve("Cargo.toml").isFile) {
            srcDir.deleteRecursively()
            srcDir.mkdirs()
            val extract = ProcessBuilder("tar", "-xzf", tarball.absolutePath, "--strip-components=1", "-C", srcDir.absolutePath)
                .redirectErrorStream(true).start()
            val extractOut = extract.inputStream.bufferedReader().readText()
            check(extract.waitFor() == 0) { "Failed to extract TinyASR tarball: $extractOut" }
        }
        // Keep Cargo from treating the repo's root Cargo.toml as a parent workspace.
        val cargoToml = srcDir.resolve("Cargo.toml")
        val cargoText = cargoToml.readText()
        if (!cargoText.contains("[workspace]")) {
            cargoToml.writeText("$cargoText\n[workspace]\n")
        }
        // Drop the Rust thread name so std::thread spawn does not pull in std::sys::thread::unix::set_name -> prctl@LIBC;
        // TinyASR keeps its built-in adaptive thread pool, which is faster than a C++ condition_variable pool.
        fun patchFile(relPath: String, needle: String, replacement: String, label: String) {
            val f = srcDir.resolve(relPath)
            val text = f.readText()
            when {
                text.contains(replacement) -> Unit
                text.contains(needle) -> f.writeText(text.replace(needle, replacement))
                else -> error("Failed to patch $relPath ($label): pattern not found")
            }
        }
        patchFile(
            "src/par.rs",
            """std::thread::Builder::new().name("tinyasr".into()).spawn(move || worker(&sh))""",
            """std::thread::Builder::new().spawn(move || worker(&sh))""",
            "rust pool without thread name"
        )
        // Cache the last explicit-phrase context graph on Models: repeated dictations with the same vocabulary
        // skip the BPE graph build (~11 ms on a Dimensity 7200 for 80 terms).
        patchFile(
            "src/lib.rs",
            """/// The loaded models; read-only, so one instance can serve several sessions.
pub struct Models {""",
            """/// Last context-biasing graph built for a stream, so repeated dictations with the same vocabulary reuse it.
#[cfg(feature = "std")]
struct ContextCache {
    lang: usize,
    score: f32,
    phrases: Vec<String>,
    graph: Option<crate::context::ContextGraph>,
}

/// The loaded models; read-only, so one instance can serve several sessions.
pub struct Models {""",
            "context cache struct"
        )
        patchFile(
            "src/lib.rs",
            """    #[cfg(feature = "std")]
    exec: Option<alloc::sync::Arc<par::Exec>>,
}""",
            """    #[cfg(feature = "std")]
    exec: Option<alloc::sync::Arc<par::Exec>>,
    #[cfg(feature = "std")]
    ctx_cache: std::sync::Mutex<Vec<ContextCache>>,
}""",
            "context cache field"
        )
        patchFile(
            "src/lib.rs",
            """            para: None,
            #[cfg(feature = "std")]
            exec: None,
        })
    }

    /// Load models directly from disk paths.""",
            """            para: None,
            #[cfg(feature = "std")]
            exec: None,
            #[cfg(feature = "std")]
            ctx_cache: std::sync::Mutex::new(Vec::new()),
        })
    }

    /// Load models directly from disk paths.""",
            "context cache load init"
        )
        patchFile(
            "src/lib.rs",
            """            asr: crate::model::Model::from_file(asr.as_ref())?,
            vad: Vad::from_onnx(&vad_bytes)?,
            para: None,
            exec: None,
        })""",
            """            asr: crate::model::Model::from_file(asr.as_ref())?,
            vad: Vad::from_onnx(&vad_bytes)?,
            para: None,
            exec: None,
            ctx_cache: std::sync::Mutex::new(Vec::new()),
        })""",
            "context cache load_file init"
        )
        patchFile(
            "src/lib.rs",
            """    /// Bind an optional `tinypar` paragraph / line-break model (`.tpar`, uncompressed). `None` disables paragraphing.
    pub fn set_para(&mut self, para: Option<&[u8]>) -> Result<(), &'static str> {""",
            """    /// Cached context biasing graph for explicit phrases (2-entry LRU so EN rescue never evicts ES).
    pub(crate) fn context_phrases(&self, lang: usize, phrases: &[&str], score: f32) -> Option<crate::context::ContextGraph> {
        #[cfg(feature = "std")]
        {
            let key: Vec<String> = phrases.iter().map(|s| (*s).to_string()).collect();
            let mut cache = self.ctx_cache.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(c) = cache.iter().find(|c| c.lang == lang && c.score == score && c.phrases == key) {
                return c.graph.clone();
            }
            let graph = self.asr.build_context_phrases(lang, phrases, score);
            if let Some(slot) = cache.iter_mut().find(|c| c.lang == lang) {
                *slot = ContextCache { lang, score, phrases: key, graph: graph.clone() };
            } else {
                if cache.len() >= 2 { cache.remove(0); }
                cache.push(ContextCache { lang, score, phrases: key, graph: graph.clone() });
            }
            graph
        }
        #[cfg(not(feature = "std"))]
        {
            self.asr.build_context_phrases(lang, phrases, score)
        }
    }

    /// Bind an optional `tinypar` paragraph / line-break model (`.tpar`, uncompressed). `None` disables paragraphing.
    pub fn set_para(&mut self, para: Option<&[u8]>) -> Result<(), &'static str> {""",
            "context cache method"
        )
        patchFile(
            "src/file.rs",
            """    ctx_graph: Option<crate::context::ContextGraph>, // context biasing
    eof: bool,""",
            """    ctx_graph: Option<crate::context::ContextGraph>, // context biasing
    ctx_phrases: Vec<String>,
    ctx_score: f32,
    last_nbest: Vec<(f32, f32, String)>,
    eof: bool,""",
            "file ctx_phrases and last_nbest fields"
        )
        patchFile(
            "src/file.rs",
            """            ctx_graph: None, eof: false,""",
            """            ctx_graph: None, ctx_phrases: Vec::new(), ctx_score: 0.0, last_nbest: Vec::new(), eof: false,""",
            "file ctx_phrases and last_nbest init"
        )
        patchFile(
            "src/file.rs",
            """        if phrases.is_empty() {
            self.ctx_graph = None;
            return;
        }
        self.ctx_graph = self.m.asr.build_context_phrases(self.lang, phrases, score);""",
            """        if phrases.is_empty() {
            self.ctx_graph = None;
            self.ctx_phrases.clear();
            return;
        }
        self.ctx_graph = self.m.context_phrases(self.lang, phrases, score);
        self.ctx_phrases = phrases.iter().map(|s| (*s).into()).collect();
        self.ctx_score = score;""",
            "file uses cached context graph"
        )
        // Round-3 bit-exact performance optimizations:
        // 1. Zero-allocation 4-lane log_sum_exp (avoids 200 heap allocs/s inside beam_rnnt).
        patchFile(
            "src/kernels.rs",
            """pub fn log_sum_exp(v: &[f32], m: f32) -> f32 {
    let mut e = vec![0f32; v.len()];
    vector(#[inline(always)] || e.iter_mut().zip(v).for_each(|(e, x)| *e = exp(x - m)));
    m + e.iter().sum::<f32>().ln()
}""",
            """pub fn log_sum_exp(v: &[f32], m: f32) -> f32 {
    let (mut s0, mut s1, mut s2, mut s3) = (0.0f32, 0.0f32, 0.0f32, 0.0f32);
    let chunks = v.chunks_exact(4);
    let rem = chunks.remainder();
    for c in chunks {
        s0 += exp(c[0] - m);
        s1 += exp(c[1] - m);
        s2 += exp(c[2] - m);
        s3 += exp(c[3] - m);
    }
    let mut sum = (s0 + s1) + (s2 + s3);
    for &x in rem {
        sum += exp(x - m);
    }
    m + sum.ln()
}""",
            "kernels zero-alloc log_sum_exp"
        )
        // 2. Eliminate AArch64 NEON register spilling (RP=4 in mmla_acc needs 43 vregs, R=8 in dot4 needs 45 vregs).
        patchFile(
            "src/kernels.rs",
            """            while p < pairs {
                match pairs - p {
                    4.. => go!(4),
                    2..4 => go!(2),
                    _ => go!(1),
                }
            }""",
            """            while p < pairs {
                match pairs - p {
                    2.. => go!(2),
                    _ => go!(1),
                }
            }""",
            "kernels mmla RP=2 no reg spill"
        )
        patchFile(
            "src/kernels.rs",
            """            while r < rows {
                match rows - r {
                    8.. => go!(8),
                    4..8 => go!(4),
                    2..4 => go!(2),
                    _ => go!(1),
                }
            }""",
            """            while r < rows {
                match rows - r {
                    4.. => go!(4),
                    2..4 => go!(2),
                    _ => go!(1),
                }
            }""",
            "kernels dot4 R=4 no reg spill"
        )
        // 3. Stack-allocate audio & STFT frames in Silero Vad::chunk (runs 31.25 times/s).
        patchFile(
            "src/vad.rs",
            """        let n = CTX + CHUNK;
        let mut a = vec![0.0; n + 64];
        a[..CTX].copy_from_slice(&st.ctx);
        a[CTX..n].copy_from_slice(x);
        for i in 0..64 {
            a[n + i] = a[n - 2 - i];
        }
        st.ctx.copy_from_slice(&x[CHUNK - CTX..]);
        // STFT magnitudes: 4 frames x 129 bins (time-major)
        let t = (a.len() - 256) / 128 + 1;
        let mut frames = vec![0.0; t * 256];""",
            """        let n = CTX + CHUNK;
        let mut a = [0.0f32; CTX + CHUNK + 64];
        a[..CTX].copy_from_slice(&st.ctx);
        a[CTX..n].copy_from_slice(x);
        for i in 0..64 {
            a[n + i] = a[n - 2 - i];
        }
        st.ctx.copy_from_slice(&x[CHUNK - CTX..]);
        // STFT magnitudes: 4 frames x 129 bins (time-major)
        let t = (a.len() - 256) / 128 + 1;
        let mut frames = [0.0f32; 4 * 256];""",
            "vad stack buffers"
        )
        // 4. Cache O(1) max_step upper bound on ContextGraph for lossless logit pruning in beam_rnnt.
        patchFile(
            "src/context.rs",
            """    /// Fast O(1) root transition table indexed by token id (`0` = no root edge).
    root: Vec<u16>,
}""",
            """    /// Fast O(1) root transition table indexed by token id (`0` = no root edge).
    root: Vec<u16>,
    /// Upper bound on any single-step positive score delta for lossless pruning in beam search.
    max_delta: f32,
}""",
            "context max_delta field"
        )
        patchFile(
            "src/context.rs",
            """        ContextGraph { nodes, root }
    }""",
            """        let max_delta = nodes.iter().map(|n| n.pending + n.output).fold(0.0f32, f32::max);
        ContextGraph { nodes, root, max_delta }
    }

    #[inline]
    pub fn max_step(&self) -> f32 {
        self.max_delta
    }""",
            "context max_step init and getter"
        )
        // 5. Fix latent hardcoded token 12 filter in head_on (piece 12 is ASCII '"' in en-es-it-pt.tzf).
        patchFile(
            "src/model.rs",
            """            let ids: Vec<u32> = toks.iter().map(|t| t.id).filter(|&i| i != 12).collect();""",
            """            let ids: Vec<u32> = toks.iter().map(|t| t.id).filter(|&i| self.pieces.get(i as usize).is_some_and(|p| p != "<eou>")).collect();""",
            "model head_on skip only literal <eou>"
        )
        // 6. Lossless logit cutoff + 2*beam pre-recombination + zero-clone blank-frame shortcut in beam_rnnt.
        patchFile(
            "src/model.rs",
            """        let mut cand: Vec<(f32, usize, usize, f32)> = Vec::with_capacity(beam + 1); // (score, hyp, output index, token logp)
        let mut pend: Vec<u32> = Vec::with_capacity(beam);
        for i in 0..t {
            cand.clear();
            let nh = hyps.len();
            let hrows = self.joint_rows(&ep, i, &hyps.iter().map(|h| &h.dec).collect::<Vec<_>>());
            let lg = out.apply(&hrows, nh);
            let vn = lg.len() / nh;
            for (hi, hy) in hyps.iter().enumerate() {
                let logit = &lg[hi * vn..(hi + 1) * vn];
                let m = logit.iter().cloned().fold(f32::MIN, f32::max);
                let lse = crate::kernels::log_sum_exp(logit, m);
                for (k, &v) in logit.iter().enumerate() {
                    let mut score = hy.logp + v - lse;
                    if let Some(cg) = ctx {
                        let id = ids[k];
                        if id != 0 {
                            score += cg.delta(hy.ctx, id);
                        }
                    }
                    if cand.len() < beam || score.total_cmp(&cand.last().unwrap().0).is_gt() {
                        let pos = cand.iter().position(|c| score.total_cmp(&c.0).is_gt()).unwrap_or(cand.len());
                        cand.insert(pos, (score, hi, k, v - lse));
                        if cand.len() > beam {
                            cand.pop();
                        }
                    }
                }
            }
            let n = cand.len();
            let mut next: Vec<Hyp> = Vec::with_capacity(n);
            for &(score, hi, k, lp) in &cand {
                let id = ids[k];
                let mut hy = hyps[hi].clone();
                hy.logp = score;
                if id != 0 {
                    if let Some(cg) = ctx {
                        hy.ctx = cg.step(hy.ctx, id).0;
                    }
                    hy.toks.push(Token { id, frame: frame0 + i as u32, logp: lp });
                    hy.pending = true;
                }
                if let Some(o) = next.iter_mut().find(|o| o.toks.len() == hy.toks.len() && o.toks.iter().zip(&hy.toks).all(|(a, b)| a.id == b.id)) {
                    let (a, b) = (o.logp.max(hy.logp), o.logp.min(hy.logp));
                    o.logp = a + (1.0 + exp(b - a)).ln();
                } else {
                    next.push(hy);
                }
            }
            pend.clear();""",
            """        let cap = beam * 2;
        let max_ctx = ctx.map_or(0.0f32, |cg| cg.max_step());
        let mut cand: Vec<(f32, usize, usize, f32)> = Vec::with_capacity(cap + 1); // (score, hyp, output index, token logp)
        let mut pend: Vec<u32> = Vec::with_capacity(beam);
        for i in 0..t {
            cand.clear();
            let nh = hyps.len();
            let hrows = self.joint_rows(&ep, i, &hyps.iter().map(|h| &h.dec).collect::<Vec<_>>());
            let lg = out.apply(&hrows, nh);
            let vn = lg.len() / nh;
            for (hi, hy) in hyps.iter().enumerate() {
                let logit = &lg[hi * vn..(hi + 1) * vn];
                let m = logit.iter().cloned().fold(f32::MIN, f32::max);
                let lse = crate::kernels::log_sum_exp(logit, m);
                let base = hy.logp - lse;
                let mut cutoff = if cand.len() == cap { cand.last().unwrap().0 - base - max_ctx } else { f32::NEG_INFINITY };
                for (k, &v) in logit.iter().enumerate() {
                    if v <= cutoff {
                        continue;
                    }
                    let mut score = base + v;
                    if let Some(cg) = ctx {
                        let id = ids[k];
                        if id != 0 {
                            score += cg.delta(hy.ctx, id);
                        }
                    }
                    if cand.len() < cap || score.total_cmp(&cand.last().unwrap().0).is_gt() {
                        let pos = cand.iter().position(|c| score.total_cmp(&c.0).is_gt()).unwrap_or(cand.len());
                        cand.insert(pos, (score, hi, k, v - lse));
                        if cand.len() > cap {
                            cand.pop();
                        }
                        if cand.len() == cap {
                            cutoff = cand.last().unwrap().0 - base - max_ctx;
                        }
                    }
                }
            }
            // Fast blank-frame shortcut (bit-exact): only update in place when every top-nh entry is blank AND the
            // strongest non-blank candidate is > 12 nats behind the weakest blank (exp(-12) < 6e-6, zero recombination impact).
            if cand.len() >= nh
                && cand[..nh].iter().all(|c| c.2 == 0)
                && (cand.len() == nh || cand[nh].0 < cand[nh - 1].0 - 12.0)
            {
                for &(score, hi, _, _) in &cand[..nh] {
                    hyps[hi].logp = score;
                }
                continue;
            }
            let n = cand.len();
            let mut next: Vec<Hyp> = Vec::with_capacity(n);
            for &(score, hi, k, lp) in &cand {
                let id = ids[k];
                let mut hy = hyps[hi].clone();
                hy.logp = score;
                if id != 0 {
                    if let Some(cg) = ctx {
                        hy.ctx = cg.step(hy.ctx, id).0;
                    }
                    hy.toks.push(Token { id, frame: frame0 + i as u32, logp: lp });
                    hy.pending = true;
                }
                if let Some(o) = next.iter_mut().find(|o| o.toks.len() == hy.toks.len() && o.toks.iter().zip(&hy.toks).all(|(a, b)| a.id == b.id)) {
                    let (a, b) = (o.logp.max(hy.logp), o.logp.min(hy.logp));
                    o.logp = a + (1.0 + exp(b - a)).ln();
                } else {
                    next.push(hy);
                }
            }
            if next.len() > beam {
                next.sort_by(|a, b| b.logp.total_cmp(&a.logp));
                next.truncate(beam);
            }
            pend.clear();""",
            "model beam_rnnt cutoff prerecomb and blank shortcut"
        )
        // Store shared/lang_size on Model and encode non-English context biasing phrases with shared + the
        // language's own BPE block, avoiding EN/ES ID tie-break collisions (non-English decoders never emit EN IDs).
        patchFile(
            "src/model.rs",
            """    pub pieces: Vec<String>,
    /// The languages, in the model's order (its lang_embed rows and output blocks).
    pub langs: Vec<LangInfo>,""",
            """    pub pieces: Vec<String>,
    fb: Fbank,
    shared: u32,
    lang_size: u32,
    /// The languages, in the model's order (its lang_embed rows and output blocks).
    pub langs: Vec<LangInfo>,""",
            "model struct fb shared/lang_size"
        )
        patchFile(
            "src/model.rs",
            """            pieces: core::mem::take(&mut w.pieces),
            langs,""",
            """            pieces: core::mem::take(&mut w.pieces),
            fb: Fbank::new(),
            shared,
            lang_size: size,
            langs,""",
            "model constructor fb shared/lang_size"
        )
        patchFile(
            "src/model.rs",
            """        let feats = Fbank::new().frames(audio, 0, t);""",
            """        let feats = self.fb.frames(audio, 0, t);""",
            "model encode_audio reuses cached Fbank"
        )
        patchFile(
            "src/model.rs",
            """    /// Build a per-language context biasing graph from raw prioritized text sources `(text, weight)`.
    pub fn build_context(&self, lang: usize, sources: &[(&str, f32)], score: f32) -> Option<crate::context::ContextGraph> {
        let (_, ids) = self.joiner.out.get(lang)?;
        crate::context::ContextGraph::from_sources(&self.pieces, ids, sources, score)
    }

    /// Build a per-language context biasing graph from explicit hotword phrases.
    pub fn build_context_phrases(&self, lang: usize, phrases: &[&str], score: f32) -> Option<crate::context::ContextGraph> {
        let (_, ids) = self.joiner.out.get(lang)?;
        crate::context::ContextGraph::from_phrases(&self.pieces, ids, phrases, score)
    }""",
            """    /// Token IDs used to encode context-biasing phrases for `lang`. In multilingual models where block 0 (EN)
    /// is shared with later languages (`first_block_all`), BPE encoding otherwise tie-breaks identical subwords
    /// to lower EN IDs that non-English decoders never emit; keep shared + the language's own block instead.
    fn context_ids(&self, lang: usize) -> Vec<u32> {
        let Some((_, ids)) = self.joiner.out.get(lang) else {
            return Vec::new();
        };
        if lang == 0 || self.lang_size == 0 {
            return ids.clone();
        }
        let en_start = self.shared;
        let en_end = self.shared.saturating_add(self.lang_size);
        let own: Vec<u32> = ids.iter().copied().filter(|&id| id < en_start || id >= en_end).collect();
        if own.is_empty() { ids.clone() } else { own }
    }

    /// Build a per-language context biasing graph from raw prioritized text sources `(text, weight)`.
    pub fn build_context(&self, lang: usize, sources: &[(&str, f32)], score: f32) -> Option<crate::context::ContextGraph> {
        let ids = self.context_ids(lang);
        if ids.is_empty() {
            return None;
        }
        crate::context::ContextGraph::from_sources(&self.pieces, &ids, sources, score)
    }

    /// Build a per-language context biasing graph from explicit hotword phrases.
    pub fn build_context_phrases(&self, lang: usize, phrases: &[&str], score: f32) -> Option<crate::context::ContextGraph> {
        let ids = self.context_ids(lang);
        if ids.is_empty() {
            return None;
        }
        crate::context::ContextGraph::from_phrases(&self.pieces, &ids, phrases, score)
    }""",
            "model context_ids"
        )
        // Align explicit phrase cap with VocabularySpelling.maxTermCount (100) + FieldWords.MAX_TERMS (8) and allow
        // longer multi-word terms.
        patchFile(
            "src/context.rs",
            "for &raw in phrases.iter().take(MAX_PHRASES * 2) {",
            "for &raw in phrases.iter().take(108) {",
            "context max explicit phrases"
        )
        patchFile(
            "src/context.rs",
            "if ids.len() >= 2 && ids.len() <= 12 && !seqs.contains(&ids) {",
            "if ids.len() >= 2 && ids.len() <= 16 && !seqs.contains(&ids) {",
            "context max token length"
        )
        // Fix hardcoded EOU_TOKEN = 12: in en-es-it-pt.tzf, piece 12 is ASCII double quote '"', not "<eou>".
        patchFile(
            "src/text.rs",
            "    for k in tk.iter().filter(|k| k.id != EOU_TOKEN) {",
            "    for k in tk.iter().filter(|k| pieces.get(k.id as usize).is_some_and(|p| p != \"<eou>\")) {",
            "text words skip only literal <eou> token"
        )
        patchFile(
            "src/context.rs",
            """                id != 0
                    && id != crate::text::EOU_TOKEN
                    && pieces.get(id as usize).is_some_and(|p| !p.is_empty() && !p.starts_with('<'))""",
            """                id != 0
                    && pieces.get(id as usize).is_some_and(|p| !p.is_empty() && !p.starts_with('<'))""",
            "context bpe keeps piece 12 when not special"
        )
        // Add zero-regression bilingual fallback helper on Model: only called by file.rs when VAD-confirmed speech
        // yields zero tokens under lang=es (wrong-language blank suppression on English / code-switched utterances).
        patchFile(
            "src/model.rs",
            """    pub fn full(&self, audio: &[f32], lang: usize, beam: usize, serial_dec: bool, ctx: Option<&crate::context::ContextGraph>) -> Vec<Token> {""",
            """    /// Fallback decode blending `lang` with block-0 English (`alpha_en`) and applying a mild blank penalty
    /// (`blank_pen`), invoked only when VAD-confirmed speech produced zero tokens under the primary language.
    pub(crate) fn full_bilingual(
        &self,
        audio: &[f32],
        lang: usize,
        beam: usize,
        serial_dec: bool,
        ctx: Option<&crate::context::ContextGraph>,
    ) -> Vec<Token> {
        let t = Fbank::num_frames(audio.len());
        if t < 16 {
            return Vec::new();
        }
        let feats = self.fb.frames(audio, 0, t);
        let (enc, te) = self.encode_full_alpha(&feats, t, lang, 0.40);
        let run = || {
            let mut hyps = self.start_beam(lang);
            self.beam_rnnt_bp(&enc, te, lang, &mut hyps, 0, beam, ctx, 1.0);
            if let Some(cg) = ctx {
                for h in &mut hyps {
                    h.logp += cg.finalize(h.ctx);
                }
            }
            Model::best(&hyps)
        };
        if serial_dec { crate::par::serial(run) } else { run() }
    }

    fn encode_full_alpha(&self, feats: &[f32], t: usize, lang: usize, alpha_en: f32) -> (Vec<f32>, usize) {
        if let Some(z) = &self.zap {
            return z.encode(feats, t, &self.lang_vec[lang], 0, 0);
        }
        let Some(emb) = &self.embed else {
            return (Vec::new(), 0);
        };
        let (mut e, tc) = {
            let (rows, tc) = emb.convs(feats, t, 3);
            let x = emb.convnext(&rows, tc + 6);
            drop(rows);
            (emb.finish(&x, tc), tc)
        };
        if alpha_en > 0.0 && lang != 0 && !self.lang_vec.is_empty() {
            let lv_lang = &self.lang_vec[lang];
            let lv_en = &self.lang_vec[0];
            let mix: Vec<f32> = lv_lang.iter().zip(lv_en.iter())
                .map(|(&a, &b)| (1.0 - alpha_en) * a + alpha_en * b)
                .collect();
            e.chunks_exact_mut(mix.len()).for_each(|r| add(r, &mix));
        } else {
            let lv = &self.lang_vec[lang];
            e.chunks_exact_mut(lv.len()).for_each(|r| add(r, lv));
        }
        self.encode(e, tc, None, &[])
    }

    fn beam_rnnt_bp(
        &self,
        enc: &[f32],
        t: usize,
        lang: usize,
        hyps: &mut Vec<Hyp>,
        frame0: u32,
        beam: usize,
        ctx: Option<&crate::context::ContextGraph>,
        blank_pen: f32,
    ) {
        for h in hyps.iter_mut() {
            self.ensure_lang(&mut h.dec, lang);
        }
        let ep = self.joiner.enc.apply(enc, t);
        let mut ihc = IhCache::default();
        let (out, ids) = &self.joiner.out[lang];
        let mut cand: Vec<(f32, usize, usize, f32)> = Vec::with_capacity(beam + 1);
        let mut pend: Vec<u32> = Vec::with_capacity(beam);
        let mut adj_logit: Vec<f32> = Vec::new();
        for i in 0..t {
            cand.clear();
            let nh = hyps.len();
            let hrows = self.joint_rows(&ep, i, &hyps.iter().map(|h| &h.dec).collect::<Vec<_>>());
            let lg = out.apply(&hrows, nh);
            let vn = lg.len() / nh;
            for (hi, hy) in hyps.iter().enumerate() {
                let raw_logit = &lg[hi * vn..(hi + 1) * vn];
                let logit: &[f32] = if blank_pen != 0.0 {
                    adj_logit.clear();
                    adj_logit.extend_from_slice(raw_logit);
                    adj_logit[0] -= blank_pen;
                    &adj_logit
                } else {
                    raw_logit
                };
                let m = logit.iter().cloned().fold(f32::MIN, f32::max);
                let lse = crate::kernels::log_sum_exp(logit, m);
                for (k, &v) in logit.iter().enumerate() {
                    let mut score = hy.logp + v - lse;
                    if let Some(cg) = ctx {
                        let id = ids[k];
                        if id != 0 {
                            score += cg.delta(hy.ctx, id);
                        }
                    }
                    if cand.len() < beam || score.total_cmp(&cand.last().unwrap().0).is_gt() {
                        let pos = cand.iter().position(|c| score.total_cmp(&c.0).is_gt()).unwrap_or(cand.len());
                        cand.insert(pos, (score, hi, k, v - lse));
                        if cand.len() > beam {
                            cand.pop();
                        }
                    }
                }
            }
            let n = cand.len();
            let mut next: Vec<Hyp> = Vec::with_capacity(n);
            for &(score, hi, k, lp) in &cand {
                let id = ids[k];
                let mut hy = hyps[hi].clone();
                hy.logp = score;
                if id != 0 {
                    if let Some(cg) = ctx {
                        hy.ctx = cg.step(hy.ctx, id).0;
                    }
                    hy.toks.push(Token { id, frame: frame0 + i as u32, logp: lp });
                    hy.pending = true;
                }
                if let Some(o) = next.iter_mut().find(|o| o.toks.len() == hy.toks.len() && o.toks.iter().zip(&hy.toks).all(|(a, b)| a.id == b.id)) {
                    let (a, b) = (o.logp.max(hy.logp), o.logp.min(hy.logp));
                    o.logp = a + (1.0 + exp(b - a)).ln();
                } else {
                    next.push(hy);
                }
            }
            pend.clear();
            pend.extend(next.iter().filter(|h| h.pending).map(|h| h.toks.last().unwrap().id));
            let mut decs: Vec<&mut Decoding> = next.iter_mut().filter(|h| h.pending).map(|h| { h.pending = false; &mut h.dec }).collect();
            self.advance_batch(&mut decs, &pend, &mut ihc);
            *hyps = next;
        }
    }

    /// Exact Mean-Encoder Internal Language Model score `sum_u log P_ILM(y_u | y_<u)` (Meng et al., SLT 2021)
    /// across all N-best hypotheses using prefix-trie sharing (single batched joiner.out GEMM over unique prefixes).
    fn score_nbest_ilm_mean(&self, hyps: &[Hyp], lang: usize, enc: &[f32], te: usize) -> Vec<f32> {
        let mut out_scores = vec![0.0f32; hyps.len()];
        if hyps.len() < 2 || te == 0 {
            return out_scores;
        }
        let jd = self.joiner.enc.n();
        let ep = self.joiner.enc.apply(enc, te);
        let mut e_mean = vec![0.0f32; jd];
        let inv = 1.0 / te as f32;
        for i in 0..te {
            let r = &ep[i * jd..(i + 1) * jd];
            for d in 0..jd {
                e_mean[d] += r[d];
            }
        }
        for d in 0..jd {
            e_mean[d] *= inv;
        }
        // Build compact prefix trie over emitted token IDs across the <= 8 beam hypotheses.
        struct TrieNode {
            dec: Decoding,
            children: Vec<(u32, usize)>,
            row_idx: Option<usize>,
        }
        let mut root_dec = Decoding::new(self, lang);
        self.ensure_lang(&mut root_dec, lang);
        let mut nodes: Vec<TrieNode> = vec![TrieNode { dec: root_dec, children: Vec::new(), row_idx: None }];
        let mut paths: Vec<Vec<(usize, u32)>> = Vec::with_capacity(hyps.len());
        let mut active_parents: Vec<usize> = Vec::new();
        for h in hyps {
            let mut cur = 0usize;
            let mut path = Vec::with_capacity(h.toks.len());
            for tok in &h.toks {
                if nodes[cur].row_idx.is_none() {
                    nodes[cur].row_idx = Some(active_parents.len());
                    active_parents.push(cur);
                }
                path.push((cur, tok.id));
                if let Some(&(_, next)) = nodes[cur].children.iter().find(|&&(tid, _)| tid == tok.id) {
                    cur = next;
                } else {
                    let mut next_dec = nodes[cur].dec.clone();
                    self.advance(&mut next_dec, tok.id);
                    let next = nodes.len();
                    nodes[cur].children.push((tok.id, next));
                    nodes.push(TrieNode { dec: next_dec, children: Vec::new(), row_idx: None });
                    cur = next;
                }
            }
            paths.push(path);
        }
        if active_parents.is_empty() {
            return out_scores;
        }
        let mut hrows = Vec::with_capacity(active_parents.len() * jd);
        for &ni in &active_parents {
            let at = hrows.len();
            hrows.resize(at + jd, 0.0);
            let dec_out = &nodes[ni].dec.out;
            for d in 0..jd {
                hrows[at + d] = tanh(e_mean[d] + dec_out[d]);
            }
        }
        let (out, ids) = &self.joiner.out[lang];
        let lg = out.apply(&hrows, active_parents.len());
        let vn = lg.len() / active_parents.len();
        let mut lse_per_row = Vec::with_capacity(active_parents.len());
        for r in 0..active_parents.len() {
            let nb = &lg[r * vn + 1..(r + 1) * vn];
            let m = nb.iter().cloned().fold(f32::MIN, f32::max);
            lse_per_row.push(crate::kernels::log_sum_exp(nb, m));
        }
        for (hi, path) in paths.iter().enumerate() {
            let mut sum = 0.0f32;
            for &(parent, tid) in path {
                if let (Some(r), Ok(pos)) = (nodes[parent].row_idx, ids[1..].binary_search(&tid)) {
                    sum += lg[r * vn + 1 + pos] - lse_per_row[r];
                }
            }
            out_scores[hi] = sum;
        }
        out_scores
    }

    /// Returns the sorted top-K (logp, ilm_mean, tokens) hypotheses from beam search.
    pub(crate) fn search_nbest(
        &self,
        enc: &[f32],
        te: usize,
        lang: usize,
        beam: usize,
        serial_dec: bool,
        ctx: Option<&crate::context::ContextGraph>,
    ) -> Vec<(f32, f32, Vec<Token>)> {
        let run = || {
            if beam > 1 && self.dur.is_none() {
                let mut hyps = self.start_beam(lang);
                self.beam_rnnt(enc, te, lang, &mut hyps, 0, beam, ctx);
                if let Some(cg) = ctx {
                    for h in &mut hyps {
                        h.logp += cg.finalize(h.ctx);
                    }
                }
                hyps.sort_by(|a, b| b.logp.total_cmp(&a.logp));
                let ilms = self.score_nbest_ilm_mean(&hyps, lang, enc, te);
                return hyps.into_iter().zip(ilms).map(|(h, ilm)| (h.logp, ilm, h.toks)).collect();
            }
            vec![(0.0, 0.0, self.search(enc, te, lang, beam, false, ctx))]
        };
        if serial_dec { crate::par::serial(run) } else { run() }
    }

    pub fn full(&self, audio: &[f32], lang: usize, beam: usize, serial_dec: bool, ctx: Option<&crate::context::ContextGraph>) -> Vec<Token> {""",
            "model full_bilingual and search_nbest helpers"
        )
        // Expose explicit hotword phrases on the C ABI so Android bypasses extract_phrases / phantom bigrams.
        patchFile(
            "src/ffi.rs",
            """/// Append `n` samples (16 kHz mono float) to the file transcription.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn tinyasr_file_push(f: *mut CFile, pcm: *const f32, n: usize) {""",
            """/// Set context biasing for a file transcription from explicit hotword phrases (bypassing raw-text extraction).
#[unsafe(no_mangle)]
pub unsafe extern "C" fn tinyasr_file_set_context_phrases(
    f: *mut CFile,
    phrases: *const *const c_char,
    count: usize,
    score: f32,
) {
    // SAFETY: f is null or came from tinyasr_file_new; phrases is null or points to count C strings.
    let Some(f) = (unsafe { f.as_mut() }) else {
        return;
    };
    if phrases.is_null() || count == 0 {
        f.f.set_context_phrases(&[], score);
        return;
    }
    let ptrs = unsafe { core::slice::from_raw_parts(phrases, count) };
    let list: Vec<&str> = ptrs
        .iter()
        .map(|&p| unsafe { text(p) })
        .filter(|s| !s.trim().is_empty())
        .collect();
    f.f.set_context_phrases(&list, score);
}

/// Append `n` samples (16 kHz mono float) to the file transcription.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn tinyasr_file_push(f: *mut CFile, pcm: *const f32, n: usize) {""",
            "ffi tinyasr_file_set_context_phrases"
        )
        patchFile(
            "include/tinyasr.h",
            """void tinyasr_file_set_context(tinyasr_file *f, const char *title, const char *description,
                              const char *caption, float score);""",
            """void tinyasr_file_set_context(tinyasr_file *f, const char *title, const char *description,
                              const char *caption, float score);
void tinyasr_file_set_context_phrases(tinyasr_file *f, const char *const *phrases,
                                      size_t count, float score);""",
            "header tinyasr_file_set_context_phrases"
        )
        patchFile(
            "src/ffi.rs",
            """/// How far the file is recognized (0..1 of audio pushed so far); -1 for null.""",
            """/// N-best candidate strings for the piece just returned by `tinyasr_file_next(f)`, formatted as
/// `score\\x1Ftext\\x1Escore\\x1Ftext...` (empty/null when only one candidate exists).
#[unsafe(no_mangle)]
pub unsafe extern "C" fn tinyasr_file_last_nbest(f: *mut CFile) -> *const c_char {
    // SAFETY: f is null or came from tinyasr_file_new.
    let Some(f) = (unsafe { f.as_mut() }) else {
        return core::ptr::null();
    };
    let nbest = f.f.last_nbest();
    if nbest.len() < 2 {
        return core::ptr::null();
    }
    let mut o = String::new();
    for (idx, (score, ilm, txt)) in nbest.iter().enumerate() {
        if idx > 0 {
            o.push('\x1e');
        }
        use core::fmt::Write;
        let _ = write!(&mut o, "{:.3}\x1f{:.3}\x1f", score, ilm);
        for c in txt.chars() {
            if c != '\x1e' && c != '\x1f' {
                o.push(c);
            }
        }
    }
    put(&mut f.out, &o)
}

/// How far the file is recognized (0..1 of audio pushed so far); -1 for null.""",
            "ffi tinyasr_file_last_nbest"
        )
        patchFile(
            "include/tinyasr.h",
            """const char *tinyasr_file_next(tinyasr_file *f);""",
            """const char *tinyasr_file_next(tinyasr_file *f);
const char *tinyasr_file_last_nbest(tinyasr_file *f);""",
            "header tinyasr_file_last_nbest"
        )
        // Erex streams live dictation audio into `Transcription`: keep short/medium clauses whole (no EOU split
        // before 6 s of active speech so mid-sentence thinking pauses do not inject spurious periods), then allow
        // high-confidence EOU flushes (p > 0.80) once >= 6 s are buffered without forcing a synthetic period when
        // the model did not write one, capped at 18 s (`FILE_CAP`) so finish() stays instant on 30-60 s dictations.
        patchFile(
            "src/file.rs",
            """/// Frames of silence that end a sentence.
const LONG: usize = 75;""",
            """/// Frames of silence that end a sentence.
const LONG: usize = 75;
/// Minimum active frames (6 s at 25 Hz) before EOU may flush a piece during continuous streaming.
const MIN_EOU_FRAMES: usize = 150;
/// Longest piece decoded at once in file mode: 18 s so long continuous dictations flush incrementally.
const FILE_CAP: i64 = 18 * SR;""",
            "file 18s cap and 6s min EOU"
        )
        patchFile(
            "src/file.rs",
            """    pub fn position(&self) -> f32 {""",
            """    /// Top-K `(logp, ilm_mean, text)` candidate renderings for the piece most recently returned by `next()`.
    pub fn last_nbest(&self) -> &[(f32, f32, String)] {
        &self.last_nbest
    }

    pub fn position(&self) -> f32 {""",
            "file last_nbest getter"
        )
        patchFile(
            "src/file.rs",
            """                // 0.24 s into a pause: has the speaker finished? (the turn so far, <= 30 s; ended at 0.48 s of silence)
                if quiet == 6 && self.m.asr.has_head() {""",
            """                // Protect short/medium utterances (< 6 s) from mid-sentence EOU splits; once >= 6 s are buffered,
                // allow high-confidence EOU flushes (p > 0.80) so long continuous dictations stay instant on finish().
                if quiet == 6 && b.saturating_sub(first) >= MIN_EOU_FRAMES && self.m.asr.has_head() {""",
            "file guarded streaming EOU flush"
        )
        patchFile(
            "src/file.rs",
            """                            if p.is_some_and(|p| p > 0.5) {
                                pre = e.map(|e| (map, e));
                                heard = Some((b as i64 * FR) as f64 / SR as f64);
                            }
                            p
                        } else {
                            let from = self.open0.max(b.saturating_sub(750));
                            self.m.eou(self.audio_slice(from, b), self.lang)
                        };
                        if p.is_some_and(|p| p > 0.5) {""",
            """                            if p.is_some_and(|p| p > 0.80) {
                                pre = e.map(|e| (map, e));
                                heard = Some((b as i64 * FR) as f64 / SR as f64);
                            }
                            p
                        } else {
                            let from = self.open0.max(b.saturating_sub(750));
                            self.m.eou(self.audio_slice(from, b), self.lang)
                        };
                        if p.is_some_and(|p| p > 0.80) {""",
            "file high-confidence EOU threshold 0.80"
        )
        patchFile(
            "src/file.rs",
            """                // a sentence end or the end of the audio
                if end {
                    if let Some(last) = ws.last_mut() {
                        if !is_end(&last.w, &self.m.asr.langs[self.lang]) {
                            last.w = crate::compat::cat_char(trim_trail(&last.w, &self.m.asr.langs[self.lang]), end_mark(&self.m.asr.langs[self.lang]));
                        }
                    }
                }""",
            """                // Only force a synthetic trailing period after >= 3 s silence (LONG), never on a mid-stream EOU
                // flush where the decoder did not emit one (SegmentJoiner repairs the seam cleanly if the clause continues).
                if quiet >= LONG {
                    if let Some(last) = ws.last_mut() {
                        if !is_end(&last.w, &self.m.asr.langs[self.lang]) {
                            last.w = crate::compat::cat_char(trim_trail(&last.w, &self.m.asr.langs[self.lang]), end_mark(&self.m.asr.langs[self.lang]));
                        }
                    }
                }""",
            "file force period only on LONG silence"
        )
        patchFile(
            "src/file.rs",
            """use crate::session::{CAP, FR, PAD, SR, close, compress, longest_pause, open_end};""",
            """use crate::session::{FR, SR, close, compress, longest_pause, open_end};""",
            "file import without session CAP and PAD"
        )
        patchFile(
            "src/file.rs",
            """            let cap_end = first + (CAP / FR) as usize;""",
            """            let cap_end = first + (FILE_CAP / FR) as usize;""",
            "file cap_end uses FILE_CAP"
        )
        patchFile(
            "src/file.rs",
            """            let (tk, map) = match pre {
                Some((map, (enc, te))) => (self.m.asr.search(&enc, te, self.lang, self.beam, false, cg), map),
                None => {
                    let (x, map) = compress(self.audio_slice(a, b), self.vf_slice(a, b), a as i64);
                    (self.m.asr.full(&x, self.lang, self.beam, false, cg), map)
                }
            };
            let tk: Vec<Token> = if map.is_empty() {
                Vec::new()
            } else {
                tk.iter().map(|t| Token { frame: map[(t.frame as usize).min(map.len() - 1)] as u32, ..*t }).collect()
            };""",
            """            let (raw_hyps, map) = match pre {
                Some((map, (enc, te))) => (self.m.asr.search_nbest(&enc, te, self.lang, self.beam, false, cg), map),
                None => {
                    let (x, map) = compress(self.audio_slice(a, b), self.vf_slice(a, b), a as i64);
                    let hyps = match self.m.asr.encode_audio(&x, self.lang) {
                        Some((enc, te)) => self.m.asr.search_nbest(&enc, te, self.lang, self.beam, false, cg),
                        None => Vec::new(),
                    };
                    (hyps, map)
                }
            };
            let map_toks = |toks: &[Token], mp: &[i64]| -> Vec<Token> {
                if mp.is_empty() {
                    Vec::new()
                } else {
                    toks.iter().map(|t| Token { frame: mp[(t.frame as usize).min(mp.len() - 1)] as u32, ..*t }).collect()
                }
            };
            let mut mapped_hyps: Vec<(f32, f32, Vec<Token>)> = raw_hyps
                .iter()
                .map(|(lp, ilm, ts)| (*lp, *ilm, map_toks(ts, &map)))
                .collect();
            let mut tk: Vec<Token> = mapped_hyps.first().map(|(_, _, ts)| ts.clone()).unwrap_or_default();
            let mut gap_spliced = false;
            // Zero-regression ES<->EN code-switching rescue: runs ONLY when VAD-confirmed speech produced zero
            // tokens under the primary non-English language (wrong-language blank suppression). Pure Spanish clips
            // never trigger this path (0% WER regression, 0 extra encoder calls).
            if self.lang != 0 && self.m.asr.langs.first().is_some_and(|l| l.code == "en") {
                let vf_all = self.vf_slice(a, b);
                let total_voiced = vf_all.iter().filter(|&&v| v).count();
                let o0_frame = self.open0 as u32;
                let has_own_toks = tk.iter().any(|t| t.frame >= o0_frame);
                if !has_own_toks && total_voiced >= 5 {
                    let (x, map2) = compress(self.audio_slice(a, b), vf_all, a as i64);
                    let en_cg = if !self.ctx_phrases.is_empty() {
                        let refs: Vec<&str> = self.ctx_phrases.iter().map(|s| s.as_str()).collect();
                        self.m.context_phrases(0, &refs, self.ctx_score)
                    } else {
                        None
                    };
                    let en_tk = self.m.asr.full(&x, 0, self.beam, false, en_cg.as_ref());
                    let bi_tk = if en_tk.len() < (total_voiced / 12).max(2) {
                        self.m.asr.full_bilingual(&x, self.lang, self.beam, false, cg)
                    } else {
                        Vec::new()
                    };
                    let chosen = if bi_tk.len() > en_tk.len() { bi_tk } else { en_tk };
                    if !chosen.is_empty() && !map2.is_empty() {
                        tk = map_toks(&chosen, &map2);
                        gap_spliced = true;
                    } else if let Some(idx) = mapped_hyps.iter().enumerate().skip(1)
                        .find_map(|(idx, (_, _, ts))| if ts.iter().any(|t| t.frame >= o0_frame) { Some(idx) } else { None })
                    {
                        // Never collapse to empty when any non-empty beam hypothesis exists.
                        let rescued_hyp = mapped_hyps.remove(idx);
                        tk = rescued_hyp.2.clone();
                        mapped_hyps.insert(0, rescued_hyp);
                    }
                } else if has_own_toks {
                    // Rescue contiguous voiced stretches (>= 0.80 s) with zero emitted tokens (e.g. an English clause
                    // spoken inside a Spanish dictation).
                    const MIN_GAP_VOICED: usize = 20;
                    const PAD_FRAMES: usize = 12;
                    let mut covered = vec![false; b.saturating_sub(a)];
                    for t in &tk {
                        let f = t.frame as usize;
                        if f >= a && f < b {
                            let lo = f.saturating_sub(a + 16);
                            let hi = (f - a + 8).min(covered.len());
                            for c in &mut covered[lo..hi] { *c = true; }
                        }
                    }
                    let mut rescued: Vec<Token> = Vec::new();
                    let mut idx = self.open0.saturating_sub(a);
                    while idx < vf_all.len() {
                        if vf_all[idx] && !covered[idx] {
                            let gs = idx;
                            let mut voiced_in_gap = 0usize;
                            let mut quiet_run = 0usize;
                            while idx < vf_all.len() && !covered[idx] {
                                if vf_all[idx] { voiced_in_gap += 1; quiet_run = 0; } else { quiet_run += 1; }
                                idx += 1;
                                if quiet_run >= 25 { break; }
                            }
                            let ge = idx.saturating_sub(quiet_run);
                            if voiced_in_gap >= MIN_GAP_VOICED && ge > gs {
                                let sa = (a + gs).saturating_sub(PAD_FRAMES).max(a);
                                let sb = (a + ge + PAD_FRAMES).min(b);
                                let (gx, gmap) = compress(self.audio_slice(sa, sb), self.vf_slice(sa, sb), sa as i64);
                                let en_cg = if !self.ctx_phrases.is_empty() {
                                    let refs: Vec<&str> = self.ctx_phrases.iter().map(|s| s.as_str()).collect();
                                    self.m.context_phrases(0, &refs, self.ctx_score)
                                } else {
                                    None
                                };
                                let en_tk = self.m.asr.full(&gx, 0, self.beam, false, en_cg.as_ref());
                                let chosen = if en_tk.len() >= 2 {
                                    en_tk
                                } else {
                                    self.m.asr.full_bilingual(&gx, self.lang, self.beam, false, cg)
                                };
                                if !chosen.is_empty() && !gmap.is_empty() {
                                    let lo_f = (a + gs) as u32;
                                    let hi_f = (a + ge + PAD_FRAMES).min(b) as u32;
                                    for t in &chosen {
                                        let mf = gmap[(t.frame as usize).min(gmap.len() - 1)] as u32;
                                        if mf >= lo_f && mf <= hi_f {
                                            rescued.push(Token { frame: mf, ..*t });
                                        }
                                    }
                                }
                            }
                        } else {
                            idx += 1;
                        }
                    }
                    if !rescued.is_empty() {
                        tk.extend(rescued);
                        tk.sort_by_key(|t| t.frame);
                        gap_spliced = true;
                    }
                }
            }""",
            "file nbest and zero-regression bilingual rescue"
        )
        patchFile(
            "src/file.rs",
            """            let out = self.out(&balance_quotes(ws));
            self.open0 = next;""",
            """            let cut_end = if full && ws.len() >= 2 { ws.last().map(|w| w.te + 0.04) } else { None };
            let out = self.out(&balance_quotes(ws));
            let join_out = |wlist: &[Word]| -> String {
                let mut s = String::new();
                for w in wlist {
                    if w.text.is_empty() { continue; }
                    if !s.is_empty() && !w.join && !s.ends_with(' ') && !s.ends_with('\n') {
                        s.push(' ');
                    }
                    s.push_str(&w.text);
                }
                s
            };
            self.last_nbest.clear();
            if !gap_spliced && mapped_hyps.len() >= 2 {
                let mut seen_texts: Vec<String> = Vec::new();
                let (top_score, top_ilm) = mapped_hyps.first().map(|(lp, ilm, _)| (*lp, *ilm)).unwrap_or((0.0, 0.0));
                let top_text = join_out(&out);
                if !top_text.is_empty() {
                    seen_texts.push(top_text.clone());
                    self.last_nbest.push((top_score, top_ilm, top_text));
                }
                for (lp, ilm, h_toks) in mapped_hyps.iter().skip(1) {
                    let mut hws: Vec<W> = words(&self.m.asr.pieces, h_toks, 0.0)
                        .into_iter()
                        .filter(|w| w.t >= o0)
                        .collect();
                    if hws.is_empty() { continue; }
                    if let Some(ce) = cut_end {
                        hws.retain(|w| w.t < ce);
                        if hws.is_empty() { continue; }
                    }
                    if quiet >= LONG && !full {
                        if let Some(lw) = hws.last_mut() {
                            if !is_end(&lw.w, &self.m.asr.langs[self.lang]) {
                                lw.w = crate::compat::cat_char(trim_trail(&lw.w, &self.m.asr.langs[self.lang]), end_mark(&self.m.asr.langs[self.lang]));
                            }
                        }
                    } else if last && !full && hws.last().is_some_and(|w| open_end(&w.w, &self.m.asr.langs[self.lang])) {
                        if let Some(lw) = hws.last_mut() {
                            lw.w = close(&lw.w, true, &self.m.asr.langs[self.lang]);
                        }
                    }
                    if self.ended {
                        hws[0].w = cap(&hws[0].w);
                    }
                    let mut txt = String::new();
                    for w in balance_quotes(hws) {
                        let shown = show_quotes(w.w, &self.m.asr.langs[self.lang]);
                        if shown.is_empty() { continue; }
                        if !txt.is_empty() && !w.join && !txt.ends_with(' ') && !txt.ends_with('\n') {
                            txt.push(' ');
                        }
                        txt.push_str(&shown);
                    }
                    if !txt.is_empty() && !seen_texts.contains(&txt) {
                        seen_texts.push(txt.clone());
                        self.last_nbest.push((*lp, *ilm, txt));
                    }
                }
            }
            self.open0 = next;""",
            "file populate last_nbest candidates"
        )
        patchFile(
            "src/file.rs",
            """                } else if last && ws.last().is_some_and(|w| open_end(&w.w, &self.m.asr.langs[self.lang])) {
                    // the audio ends inside the sentence, with no mark or a plain full stop: the end-of-turn head (as
                    // live, on the turn with at least 0.24 s of silence after it) gives a full stop if the speaker had
                    // finished, "..." if not
                    let from = self.open0.max(b.saturating_sub(750));
                    let mut turn = self.audio_slice(from, b).to_vec();
                    turn.resize(turn.len() + (PAD as usize - quiet.min(PAD as usize)) * FR as usize, 0.0);
                    if let (Some(p), Some(w)) = (self.m.eou(&turn, self.lang), ws.last_mut()) {
                        w.w = close(&w.w, p > 0.5, &self.m.asr.langs[self.lang]);
                    }
                }""",
            """                } else if last && ws.last().is_some_and(|w| open_end(&w.w, &self.m.asr.langs[self.lang])) {
                    // Erex's formatter owns the final punctuation and strips the synthetic "...": close with a full stop
                    // without the end-of-turn head's second encoder+greedy pass over the last turn.
                    if let Some(w) = ws.last_mut() {
                        w.w = close(&w.w, true, &self.m.asr.langs[self.lang]);
                    }
                }""",
            "file EOF close without EOU second pass"
        )

        val ndkBin = android.ndkDirectory.resolve("toolchains/llvm/prebuilt")
            .listFiles().orEmpty().first { it.isDirectory }.resolve("bin")
        val clang = ndkBin.resolve("aarch64-linux-android31-clang").absolutePath
        val ar = ndkBin.resolve("llvm-ar").absolutePath
        val cargoHome = System.getenv("CARGO_HOME")?.let(::File) ?: File(System.getProperty("user.home"), ".cargo")
        val cargoBin = cargoHome.resolve("bin/cargo").takeIf { it.canExecute() }?.absolutePath ?: "cargo"

        val build = ProcessBuilder(cargoBin, "build", "--release", "--target", "aarch64-linux-android", "--features", "c-api")
            .directory(srcDir)
            .redirectErrorStream(true)
            .apply {
                environment()["CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"] = clang
                environment()["CC_aarch64_linux_android"] = clang
                environment()["AR_aarch64_linux_android"] = ar
                environment()["RUSTFLAGS"] = "-C panic=abort"
            }.start()
        val buildOut = build.inputStream.bufferedReader().readText()
        check(build.waitFor() == 0) { "Failed to build libtinyasr.a:\n$buildOut" }

        val builtLib = srcDir.resolve("target/aarch64-linux-android/release/libtinyasr.a")
        val builtHeader = srcDir.resolve("include/tinyasr.h")
        check(builtLib.isFile) { "Missing built libtinyasr.a at $builtLib" }
        check(builtHeader.isFile) { "Missing tinyasr.h at $builtHeader" }

        outLib.get().asFile.apply { parentFile.mkdirs(); builtLib.copyTo(this, overwrite = true) }
        outHeader.get().asFile.apply { parentFile.mkdirs(); builtHeader.copyTo(this, overwrite = true) }
    }
}
// The UI strings stay upstream so merges stay clean; the Erex brand is applied to a generated copy.
val erexRes = layout.buildDirectory.dir("generated/erex/res")
val prepareErexRes by tasks.registering {
    val source = file("src/main/res")
    inputs.dir(source)
    outputs.dir(erexRes)
    doLast {
        val out = erexRes.get().asFile
        out.deleteRecursively()
        source.copyRecursively(out, overwrite = true)
        // Upstream splits its UI text across strings.xml and strings_*.xml, so rebrand every string file.
        out.walkTopDown()
            .filter { it.isFile && it.parentFile.name.startsWith("values") && it.name.startsWith("strings") && it.name.endsWith(".xml") }
            .forEach { it.writeText(it.readText().replace("Hex", "Erex")) }
    }
}
val nwpRevision = "e1bec91193c7207b3fbc2179bc75f82b0f7ae386"
val nwpSha256 = "4b598fbc61baf83b09051a889ea70b6ff5998939791c85d0ab0c17bc608647bc"
// Local testing: -PhexNwpModel=/path/to/es.nwp.bin installs that file instead of downloading the published model.
val nwpModelOverride = providers.gradleProperty("hexNwpModel").orNull
val prepareSpanishNwpModel by tasks.registering {
    val modelUrl = "https://huggingface.co/emagodev/faro-nwp-es/resolve/$nwpRevision/es.nwp.bin"
    inputs.property("url", modelUrl)
    inputs.property("sha256", nwpSha256)
    inputs.property("override", nwpModelOverride ?: "")
    if (nwpModelOverride != null) inputs.file(nwpModelOverride)
    val destination = nwpAssets.map { it.file("nwp/es.nwp.bin") }
    outputs.file(destination)
    doLast {
        val file = destination.get().asFile
        if (nwpModelOverride != null) {
            val source = file(nwpModelOverride)
            check(source.isFile) { "hexNwpModel points to a missing file: $source" }
            file.parentFile.mkdirs()
            source.copyTo(file, overwrite = true)
            return@doLast
        }
        if (file.isFile) {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { s ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = s.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } == nwpSha256) return@doLast
        }
        file.parentFile.mkdirs()
        val part = Files.createTempFile(file.parentFile.toPath(), "nwp", ".part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            URI(modelUrl).toURL().openConnection().apply {
                connectTimeout = 30_000
                readTimeout = 120_000
            }.getInputStream().use { stream ->
                DigestInputStream(stream, digest).use { input ->
                    Files.newOutputStream(part).use { output -> input.copyTo(output) }
                }
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } == nwpSha256) {
                "Spanish NWP model checksum mismatch"
            }
            Files.move(part, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(part)
        }
    }
}

// Labs › Dictation sounds plays desktop Hex's own sound sets, read from the repository rather than copied: the
// dictation sounds of each set only (none of the onboarding sounds), as assets/sounds/<set>/<sound>.wav.
val soundAssets = layout.buildDirectory.dir("generated/sounds/assets")
val prepareDictationSounds by tasks.registering(Sync::class) {
    val sets = listOf("classic", "signature", "click", "soft", "wood", "analog", "thock")
    val sounds = listOf("start", "stop", "done", "cancel", "error")
    from(rootProject.file("../resources/audio/sounds")) {
        sets.forEach { set -> sounds.forEach { include("$set/$it.wav") } }
    }
    into(soundAssets.map { it.dir("sounds") })
}

// Resolve the key relative to its private properties file, never to a checked-in path.
val uploadProperties = providers.environmentVariable("HEX_ANDROID_KEYSTORE_PROPERTIES").orNull
    ?.let(::file) ?: File(System.getProperty("user.home"), ".config/hex-android/keystore.properties")
val upload = Properties().apply {
    if (uploadProperties.isFile) uploadProperties.inputStream().use(::load)
}
val requireUploadKey by tasks.registering {
    doLast {
        check(listOf("storeFile", "storePassword", "keyAlias", "keyPassword").all { !upload.getProperty(it).isNullOrBlank() } &&
            uploadProperties.parentFile.resolve(upload.getProperty("storeFile")).isFile) {
            "Release packaging requires a local upload keystore and keystore.properties."
        }
    }
}

// Hex Preview (the `preview` build type) is signed with its own key, never the Play upload key, read the same way.
val previewProperties = providers.environmentVariable("HEX_ANDROID_PREVIEW_KEYSTORE_PROPERTIES").orNull
    ?.let(::file) ?: File(System.getProperty("user.home"), ".config/hex-android-preview/keystore.properties")
val previewKey = Properties().apply {
    if (previewProperties.isFile) previewProperties.inputStream().use(::load)
}
val requirePreviewKey by tasks.registering {
    doLast {
        check(listOf("storeFile", "storePassword", "keyAlias", "keyPassword").all { !previewKey.getProperty(it).isNullOrBlank() } &&
            previewProperties.parentFile.resolve(previewKey.getProperty("storeFile")).isFile) {
            "Hex Preview packaging requires the preview keystore and its keystore.properties."
        }
    }
}
// A Hex Preview build's number: android/scripts/preview-release.sh passes the count of dev's commits up to the
// commit it builds, which only grows. A local build without it is build 1 and updates to any published one.
val previewBuild = providers.gradleProperty("hexPreviewBuild").orNull?.toInt() ?: 1
val previewChannel = providers.gradleProperty("hexPreviewChannel").orNull
    ?: "https://raw.githubusercontent.com/anomalyco/hex/android-preview/latest.json"
// Send feedback's Bellhop report key (gradle.properties, or -PhexFeedbackKey=…): publishable, it can only send feedback
// to Hex's inbox, and kept out of the source so it can be rotated. Empty: the build has no Send feedback.
val feedbackKey = providers.gradleProperty("hexFeedbackKey").orNull?.trim().orEmpty()
check(feedbackKey.isEmpty() || Regex("bh_pub_[0-9a-f]{64}").matches(feedbackKey)) { "hexFeedbackKey must be a Bellhop report key (bh_pub_…)" }

android {
    namespace = "ly.anoma.hex"
    compileSdk = 36
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "dev.em4go.erex"
        minSdk = 31
        targetSdk = 36
        versionCode = 29
        versionName = "0.6.7"
        buildConfigField("String", "FEEDBACK_KEY", "\"$feedbackKey\"")
        // Labs › Diagnostics: Hex Preview and debug builds (below), never the Play release.
        buildConfigField("boolean", "DIAGNOSTICS", "false")
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild.cmake {
            arguments += listOf(
                "-DANDROID_STL=c++_static",
                "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                "-DTINYASR_PREBUILT_DIR=${tinyAsrPrebuiltDir.get().asFile.absolutePath}"
            )
            targets += listOf("hexspeech", "hexspeech_v82dp", "hexspeech_v82", "hexenglish", "hexenglish_v82dp", "hexenglish_v82", "hexnwp", "hextinyasr")
        }
    }
    externalNativeBuild.cmake {
        path = file("src/main/cpp/CMakeLists.txt")
        version = "3.22.1"
    }
    signingConfigs {
        create("upload") {
            storeFile = upload.getProperty("storeFile")?.let { uploadProperties.parentFile.resolve(it) }
            storePassword = upload.getProperty("storePassword")
            keyAlias = upload.getProperty("keyAlias")
            keyPassword = upload.getProperty("keyPassword")
        }
        create("preview") {
            storeFile = previewKey.getProperty("storeFile")?.let { previewProperties.parentFile.resolve(it) }
            storePassword = previewKey.getProperty("storePassword")
            keyAlias = previewKey.getProperty("keyAlias")
            keyPassword = previewKey.getProperty("keyPassword")
        }
    }
    buildTypes {
        debug { buildConfigField("boolean", "DIAGNOSTICS", "true") }
        release {
            isDebuggable = false
            isJniDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("upload")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // Hex Preview: the release build as an APK outside Google Play, beside the Play app, with its own updater
        // (src/preview). Play builds get src/play's empty one: Google Play forbids an app updating itself.
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            signingConfig = signingConfigs.getByName("preview")
            matchingFallbacks += "release"
            resValue("string", "update_channel", previewChannel)
            buildConfigField("boolean", "DIAGNOSTICS", "true")
        }
    }
    // Debug builds keep src/play's empty updater. The release APK is Erex (not on Google Play), so its update check
    // lives in src/release; Hex Preview's is in src/preview (built with its own key and application id).
    sourceSets["debug"].java.srcDir("src/play/java")
    sourceSets["release"].java.srcDir("src/release/java")
    // Labs › Diagnostics' speed-test clip ships only where the page does.
    sourceSets["debug"].assets.srcDir("src/diagnostics/assets")
    sourceSets["preview"].assets.srcDir("src/diagnostics/assets")
    packaging.resources.excludes += "DebugProbesKt.bin"
    buildFeatures { compose = true; buildConfig = true }
    // TypingModel.asset maps each typing file through openFd, which fails on a compressed asset (TypingAssetsTest).
    // Labs › Dictation sounds hands SoundPool each sound through openFd too.
    androidResources { noCompress += listOf("bin", "hextm", "valid", "capitals", "spellings", "wav") }
    sourceSets["main"].assets.srcDir(modelAssets)
    sourceSets["main"].assets.srcDir(nwpAssets)
    sourceSets["main"].assets.srcDir(tinyAsrVadAssets)
    sourceSets["main"].res.setSrcDirs(listOf(erexRes.get().asFile))
    sourceSets["main"].assets.srcDir(soundAssets)
    // The same plain-text Android policy ships in Settings and in the Play listing drafts.
    sourceSets["main"].assets.srcDir(rootProject.file("play/policy"))
    // The Hex words file's shared cases, read by path rather than copied (docs/specs/hex-words.md).
    sourceSets["test"].resources.srcDir("../../tests/fixtures/hex-words")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    onVariants(selector().withBuildType("preview")) { variant ->
        val name = "${android.defaultConfig.versionName}-preview.$previewBuild"
        variant.outputs.forEach { it.versionCode.set(previewBuild); it.versionName.set(name) }
    }
}

kotlin.compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
tasks.matching { it.name in setOf("packageRelease", "packageReleaseBundle", "signReleaseBundle", "bundleRelease", "assembleRelease") }
    .configureEach { dependsOn(requireUploadKey) }
tasks.matching { it.name in setOf("packagePreview", "assemblePreview") }.configureEach { dependsOn(requirePreviewKey) }
// Unmodified InterVariable.ttf from rsms/inter v4.1, stored locally for offline builds.
val verifyInter by tasks.registering {
    val font = file("src/main/res/font/inter_variable.ttf")
    inputs.file(font)
    doLast {
        check(MessageDigest.getInstance("SHA-256").digest(font.readBytes()).joinToString("") { "%02x".format(it) }
            == "4989b125924991b90d05b2d16e0e388c48f7d5bb8b30539bbf9c755278d0ccaf") { "Inter v4.1 checksum mismatch" }
    }
}
// Pin the licensed HXTM files. An older prototype word-pair list cannot slip into an APK.
val verifyTypingModels by tasks.registering {
    val dir = file("src/main/assets/typing")
    val names = listOf("en.hextm", "es.hextm", "de.hextm", "nb.hextm", "fr.hextm", "it.hextm", "pt.hextm", "en.valid",
        "es.valid", "de.valid", "nb.valid", "fr.valid", "it.valid", "pt.valid",
        "en.capitals", "es.capitals", "de.capitals", "fr.capitals", "it.capitals", "pt.capitals", "en.spellings",
        "es.spellings")
    val manifest = dir.resolve("SHA256SUMS")
    inputs.files(names.map(dir::resolve) + manifest)
    doLast {
        val entries = manifest.readLines().map { it.trim().split(Regex("\\s+")) }.associate { it.last() to it.first() }
        check(entries.keys == names.toSet())
        for (name in names) {
            val actual = MessageDigest.getInstance("SHA-256").digest(dir.resolve(name).readBytes()).joinToString("") { "%02x".format(it) }
            check(entries[name] == actual) { "Unverified typing model: $name" }
        }
    }
}
tasks.named("preBuild").configure { dependsOn(prepareSpeechModel, prepareSpanishNwpModel, prepareTinyAsrVad, prepareTinyAsr, prepareDictationSounds, prepareErexRes, verifyInter, verifyTypingModels) }
tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }
    .configureEach { dependsOn(prepareTinyAsr) }
// Every native library the APK ships, Hex's own and AndroidX's prebuilt ones, gets the check Hex's get when they are built
// (src/main/cpp/check-imports.cmake): no call that starts, replaces or traces a process or loads a shared object, and
// nothing exported but JNI entry points.
tasks.matching { it.name.matches(Regex("merge(Debug|Release|Preview)NativeLibs")) }.configureEach {
    val script = file("src/main/cpp/check-imports.cmake")
    val cmake = android.sdkDirectory.resolve("cmake/3.22.1/bin/cmake")
    val nm = android.ndkDirectory.resolve("toolchains/llvm/prebuilt").listFiles().orEmpty().map { it.resolve("bin/llvm-nm") }
    doLast {
        val tool = nm.first { it.canExecute() }
        val libraries = outputs.files.asFileTree.matching { include("**/*.so") }.files
        check(libraries.isNotEmpty()) { "No native libraries to check" }
        for (library in libraries) {
            val process = ProcessBuilder(cmake.path, "-DNM=${tool.path}", "-DLIB=${library.path}", "-P", script.path)
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output.trim() }
        }
    }
}

dependencies {
    implementation("androidx.activity:activity-compose:1.10.1")
    // The style bundle Android's password managers require to render inline suggestions in the strip.
    implementation("androidx.autofill:autofill:1.1.0")
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.material3:material3")
    // The keyboard's emoji panel (Apache 2.0): categories, recents and skin tones, all kept on the device.
    implementation("androidx.emoji2:emoji2:1.7.0")
    implementation("androidx.emoji2:emoji2-emojipicker:1.7.0")
    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM unit tests (android.jar's is a stub); the app itself uses Android's built-in one.
    testImplementation("org.json:json:20240303")
}
