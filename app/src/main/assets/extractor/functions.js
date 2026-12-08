const { PDFDocument } = PDFLib;

if (typeof browser == "undefined") {
    globalThis.browser = chrome;
}

let rateLimitHostTimes = { };
let nativeDownloadSessions = 0;


// Normalize any ArrayBuffer / TypedArray into a globalThis.Uint8Array.
// Avoid structuredClone({transfer}) here: transferring the wrong object type
// throws, and a misspelled option silently did nothing.
function toGlobalUint8Array(buf) {
    if (buf instanceof Uint8Array && buf.constructor === Uint8Array) {
        return buf;
    }
    if (buf instanceof ArrayBuffer) {
        return new Uint8Array(buf);
    }
    if (ArrayBuffer.isView(buf)) {
        return new Uint8Array(buf.buffer.slice(buf.byteOffset, buf.byteOffset + buf.byteLength));
    }
    return new Uint8Array(buf);
}

// check image bytes if it's a Jpeg
function isJPEG(data){
    if (data.length < 2) {
        return false;
    }
    let jpgMgck = [0xff, 0xd8];
    if(data[0] === jpgMgck[0] && data[1] === jpgMgck[1]){
        return true;
    }

    return false;
}
// check image bytes if it's a Png
function isPNG(data){
    if (data.length < 2) {
        return false;
    }
    let pngMgck = [0x89, 0x50];
    if(data[0] === pngMgck[0] && data[1] === pngMgck[1]){
        return true;
    }

    return false;
}
// transform image bytes via caller-supplied function, into jpeg format
// input and output are Uint8Array type
// xform function takes original rendered image and canvas for drawing new image
function xformToJpeg(imageBytes, xform) {
    return new Promise((resolve, reject) => {
        let blob = new Blob( [ imageBytes ], { type: "image/jpeg" } );
        let imageUrl = URL.createObjectURL(blob);

        let image = new Image();
        image.addEventListener("load", () => {
            let canvas = document.createElement("canvas");
            canvas.width = image.naturalWidth;
            canvas.height = image.naturalHeight;
            xform(image, canvas);
            canvas.toBlob((blob) => {
                if (blob === null) {
                    reject("blobify error");
                } else {
                    resolve(blob.arrayBuffer().then((buf) => {
                        // guarantee returned object is instance of globalThis.Uint8Array
                        // some library code will fail if it is window.Uint8Array instead
                        return toGlobalUint8Array(buf);
                    }));
                }
                URL.revokeObjectURL(imageUrl);
            }, "image/jpeg");
        });
        image.addEventListener("error", () => {
            reject("conversion error");
            URL.revokeObjectURL(imageUrl);
        });
        image.src = imageUrl;
    });
}
// convert image from imageBytes (Uint8Array) to jpeg as Uint8Array
function imageToJpeg(imageBytes) {
    return xformToJpeg(imageBytes, (image, canvas) => {
        canvas.getContext("2d").drawImage(image, 0, 0)
    });
}
// Function wrapping code.
// fn - reference to function.
// context - what you want "this" to be.
// params - array of parameters to pass to function.
function wrapFunction(fn, context, params) {
    return function() {
        fn.apply(context, params);
    };
}
async function handleFetchError(err, hostname) {
    const errorMessage = document.getElementById("md-error-message");
    if (errorMessage === null) {
        return false;
    }

    if (err === "PERMISSION_FAILURE") {
        errorMessage.textContent = "There was an error downloading a file due to " +
            "missing permission to access the website \"" + hostname + "\". Permission " +
            "for that can be added manually in the Manga Downloader+ options page.";
    } else if (err === "PERMISSION_OK") {
        errorMessage.textContent = "There was an error downloading a file. If the " +
            "download request was a redirected, this may be due to missing permission " +
            "to access the redirect target website. Permission for that can be added " +
            "manually in the Manga Downloader+ options page; however, the redirect " +
            "target cannot be determeined automatically.";
    } else {
        return false;
    }

    return new Promise((resolve, reject) => {
        const errorDialog = document.getElementById("md-floatDiv-error");
        errorDialog.style.display = "block";
        const optionsButton = document.getElementById("md-options-button");
        const retryButton = document.getElementById("md-retry-button");
        const closeButton = errorDialog.querySelector("span.md-float-close");

        function handleOptions(event) {
            browser.runtime.sendMessage({cmd: "openOptions"});
        }

        function handleRetry(event) {
            done(true);
        }

        function handleClose(event) {
            done(false);
        }

        function done(result) {
            optionsButton.removeEventListener("click", handleOptions);
            retryButton.removeEventListener("click", handleRetry);
            closeButton.removeEventListener("click", handleClose);
            errorDialog.style.display = "none";
            resolve(result);
        }

        optionsButton.addEventListener("click", handleOptions);
        retryButton.addEventListener("click", handleRetry);
        closeButton.addEventListener("click", handleClose);
    });
}
// Android blocks cleartext traffic. Resolve relative URLs and upgrade HTTP
// references before they cross the native bridge.
function normalizeAndroidHttpsUrl(raw, base) {
    const parsed = new URL(String(raw), base || window.location.href);
    if (parsed.protocol === "http:") parsed.protocol = "https:";
    if (parsed.protocol !== "https:") throw new Error("Only HTTPS requests are supported");
    return parsed.href;
}

// Run a fetch() through the background task if cross-origin
async function fetchTextNoRateLimit(url, ref) {
    url = normalizeAndroidHttpsUrl(url, window.location.href);
    ref = normalizeAndroidHttpsUrl(ref || window.location.href, window.location.href);
    const urlOrigin = new URL(url).origin;
    const refOrigin = new URL(ref).origin;
    if (urlOrigin == window.location.origin && refOrigin == window.location.origin) {
        return fetch(url, {referrer: ref, referrerPolicy: "no-referrer-when-downgrade", credentials: "include"}).then((res) => res.text());
    }

    // mimic strict origin referrer policy
    if (refOrigin != urlOrigin) {
        ref = refOrigin + "/";
    }
    const res = await browser.runtime.sendMessage({cmd: "fetchText", url: url, referrer: ref});
    if (res[0]) {
        return res[1];
    }
    const retry = await handleFetchError(res[1], new URL(url).hostname);
    if (retry) {
        return fetchText(url, ref);
    }
    throw res[1];
}
function base64ToBytes(b64) {
    const bin = atob(b64);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) {
        out[i] = bin.charCodeAt(i);
    }
    return out;
}
async function fetchImageNoRateLimit(url, ref) {
    url = normalizeAndroidHttpsUrl(url, window.location.href);
    ref = normalizeAndroidHttpsUrl(ref || window.location.href, window.location.href);
    const urlOrigin = new URL(url).origin;
    const refOrigin = new URL(ref).origin;
    if (urlOrigin == window.location.origin && refOrigin == window.location.origin) {
        return fetch(url, {referrer: ref, referrerPolicy: "no-referrer-when-downgrade", credentials: "include"})
            .then((res) => res.arrayBuffer()).then((buf) => {
                // guarantee returned object is instance of globalThis.Uint8Array
                // some library code will fail if it is window.Uint8Array instead
                return toGlobalUint8Array(buf);
            });
    }

    // mimic strict origin referrer policy
    if (refOrigin != urlOrigin) {
        ref = refOrigin + "/";
    }
    const res = await browser.runtime.sendMessage({cmd: "fetchImage", url: url, referrer: ref});
    if (res[0]) {
        return base64ToBytes(res[1]);
    }
    const retry = await handleFetchError(res[1], new URL(url).hostname);
    if (retry) {
        return rateLimitWrapper(fetchImageNoRateLimit, url, ref);
    }
    throw res[1];
}
// This is a very basic rate limit that just imposes a minimum time delay
// between subsequent requests to the same host.
async function rateLimitWrapper(func, url, ref) {
    let hostname = new URL(url).hostname;
    let now = performance.now(); // monotonic time, avoids dealing with time going backwards
    let nextTime = now;
    let params = getRateLimitParams();

    if (hostname in rateLimitHostTimes) {
        nextTime = Math.max(now, rateLimitHostTimes[hostname]);
    }
    rateLimitHostTimes[hostname] = nextTime + params.min + params.rand * Math.random();
    if (nextTime > now) {
        return new Promise(resolve => setTimeout(resolve, nextTime - now)).then(() => {
            return func(url, ref);
        });
    } else {
        return func(url, ref);
    }
}
// Fetch URL as string
async function fetchText(url, ref) {
    return rateLimitWrapper(fetchTextNoRateLimit, url, ref);
}
// Fetch URL as Uint8Array
// Parallel prefetch: start downloading all images of a chapter at once
// (limited number in flight), then the normal sequential loops just pick up
// the already-downloaded bytes from this cache.
// Stitch all image strips of a chapter onto ONE continuous PDF page (no breaks).
// PDF viewers cannot handle pages taller than ~14400 units, so a very long
// chapter is scaled down uniformly (same pixels, just smaller page units) to
// fit. Viewers fit the page to the window width, so it looks the same.
const PDF_MAX_PAGE_HEIGHT = 14000;
// Slightly overlap adjacent source images to prevent PDF viewers showing
// thin horizontal hairline gaps where two image edges meet.
const PDF_IMAGE_SEAM_OVERLAP = 2;
function createPdfStacker(pdfDoc) {
    let pending = [];
    let height = 0;
    let width = 0;
    function flush() {
        if (pending.length === 0) {
            return;
        }
        const scale = Math.min(1, (PDF_MAX_PAGE_HEIGHT - PDF_IMAGE_SEAM_OVERLAP) / height);
        const pageW = width * scale;
        const pageH = height * scale + PDF_IMAGE_SEAM_OVERLAP;
        const page = pdfDoc.addPage([pageW, pageH]);
        let y = pageH;
        for (let i = 0; i < pending.length; i++) {
            const item = pending[i];
            const h = item.h * scale;
            y -= h;
            const overlap = i === 0 ? 0 : PDF_IMAGE_SEAM_OVERLAP;
            page.drawImage(item.image, {
                x: 0,
                y: y - overlap,
                width: pageW,
                height: h + overlap
            });
        }
        pending = [];
        height = 0;
        width = 0;
    }
    function add(image) {
        let h;
        if (pending.length === 0) {
            width = image.width;
            h = image.height;
        } else {
            h = image.height * (width / image.width);
        }
        pending.push({ image: image, h: h });
        height += h;
    }
    function discard() {
        pending = [];
        height = 0;
        width = 0;
    }
    return { add: add, flush: flush, discard: discard };
}
const imagePrefetchCache = new Map();
// Four concurrent requests keep the network busy. A rolling eight-page window
// bounds retained image bytes without serializing downloads or prefetching a
// whole chapter into WebView memory.
const PREFETCH_PARALLEL = 2;
const PREFETCH_WINDOW = 4;
let activePrefetchWindow = null;
// progress bar follows images as they FINISH downloading (any order);
async function startNativeDownload(title) {
    if (!window.MangaNativeBridge) return;
    nativeDownloadSessions++;
    try {
        await window.MangaNativeBridge.send("startDownload", {
            title: String(title || "Downloading manga").slice(0, 120)
        });
    } catch (error) {
        nativeDownloadSessions = Math.max(0, nativeDownloadSessions - 1);
        console.log("Unable to start Android background download service: " + error);
    }
}
function finishNativeDownload() {
    if (nativeDownloadSessions <= 0 || !window.MangaNativeBridge) return;
    nativeDownloadSessions--;
    window.MangaNativeBridge.send("finishDownload", {}).catch(error =>
        console.log("Unable to finish Android download service: " + error)
    );
}
function makeFetchProgress(progressBar) {
    return () => {
        progressBar.fetchedNum = (progressBar.fetchedNum || 0) + 1;
        const total = progressBar.imageCount;
        const pct = total ? Math.min(100, (progressBar.fetchedNum * 100) / total) : 100;
        progressBar.style.width = pct.toFixed(2) + "%";
        progressBar.textContent = pct.toFixed(2) + "%";
        if (window.MangaNativeBridge) {
            if (nativeDownloadSessions === 0) nativeDownloadSessions = 1;
            window.MangaNativeBridge.send("reportProgress", {
                progress: Math.min(99, Math.round(pct)),
                detail: "Downloading manga pages (" + progressBar.fetchedNum + "/" + total + ")"
            });
        }
    };
}
function prefetchImages(urls, ref, onDone) {
    if (activePrefetchWindow) activePrefetchWindow.cancelled = true;
    const state = { consumed: 0, cancelled: false };
    activePrefetchWindow = state;
    const queue = [];
    for (let raw of urls) {
        const u = raw.trim().replace(/^http:/i, "https:");
        if (imagePrefetchCache.has(u)) continue;
        let deferred = {};
        deferred.promise = new Promise((resolve, reject) => {
            deferred.resolve = resolve;
            deferred.reject = reject;
        });
        deferred.promise.catch(() => {});
        imagePrefetchCache.set(u, deferred.promise);
        queue.push([u, deferred]);
    }
    let next = 0;
    async function worker() {
        while (!state.cancelled && next < queue.length) {
            // Never get more than eight pages ahead of the ordered consumer.
            if (next >= Math.min(queue.length, state.consumed + PREFETCH_WINDOW)) {
                await new Promise(resolve => setTimeout(resolve, 25));
                continue;
            }
            const [u, deferred] = queue[next++];
            let lastErr = null;
            let bytes = null;
            for (let attempt = 0; attempt < 4 && bytes === null && !state.cancelled; attempt++) {
                try {
                    const got = await rateLimitWrapper(fetchImageNoRateLimit, u, ref);
                    if (!got || got.length === 0) throw new Error("Empty image response");
                    bytes = got;
                } catch (e) {
                    lastErr = e;
                    if (e === "PERMISSION_FAILURE" || e === "PERMISSION_OK") break;
                    if (attempt < 3) await new Promise(resolve => setTimeout(resolve, 700 * (attempt + 1)));
                }
            }
            if (state.cancelled) {
                imagePrefetchCache.delete(u);
                deferred.reject(new Error("Image prefetch cancelled"));
            } else if (bytes !== null) {
                deferred.resolve(bytes);
                if (onDone) {
                    try { onDone(); } catch (e) { console.log(e); }
                }
            } else {
                deferred.reject(lastErr || new Error("Image download failed"));
            }
        }
    }
    for (let k = 0; k < PREFETCH_PARALLEL; k++) worker();
}
async function fetchImage(url, ref) {
    const normalized = url.trim().replace(/^http:/i, "https:");
    if (imagePrefetchCache.has(normalized)) {
        const p = imagePrefetchCache.get(normalized);
        imagePrefetchCache.delete(normalized);
        if (activePrefetchWindow) activePrefetchWindow.consumed++;
        return p;
    }
    return rateLimitWrapper(fetchImageNoRateLimit, normalized, ref);
}
function clearPrefetchImages(urls) {
    if (activePrefetchWindow) {
        activePrefetchWindow.cancelled = true;
        activePrefetchWindow = null;
    }
    for (const raw of urls || []) {
        imagePrefetchCache.delete(raw.trim().replace(/^http:/i, "https:"));
    }
}
// WebMessageListener transports messages through Android's IPC boundary.
// Bound batch payloads so large selections cannot exceed the message transaction size.
async function enqueueNativeBatch(mode, chapters) {
    const normalizedChapters = chapters.map(chapter => {
        const referrer = new URL(String(chapter.referrer || location.href), location.href);
        if (referrer.protocol === "http:") referrer.protocol = "https:";
        if (referrer.protocol !== "https:") throw new Error("Chapter page must use HTTPS");
        const urls = Array.from(chapter.urls || []).map(raw => {
            const url = new URL(String(raw), referrer.href);
            if (url.protocol === "http:") url.protocol = "https:";
            if (url.protocol !== "https:") throw new Error("Only HTTPS image URLs are supported");
            return url.href;
        });
        return { ...chapter, referrer: referrer.href, urls: urls };
    });
    let rateLimit = { min: 100, rand: 50 };
    try {
        if (typeof getRateLimitParams === "function") rateLimit = getRateLimitParams();
    } catch (_) { }
    const serialized = JSON.stringify({ mode: mode, chapters: normalizedChapters, rateLimit: rateLimit });
    const byteLength = new TextEncoder().encode(serialized).length;
    if (byteLength > 256 * 1024) {
        throw new Error("This selection is too large for one background request. Select fewer chapters and split the batch.");
    }
    return window.MangaNativeBridge.send("enqueueBatch", {
        mode: mode,
        chapters: normalizedChapters,
        rateLimit: rateLimit
    });
}

// make pdf/zip from images stored in a button
async function embedImages(pdfButton, zipButton, type, half = false) {
    // Keep Android single-chapter work independent of the WebView lifecycle.
    if (window.MangaNativeBridge && typeof window.MangaNativeBridge.send === "function") {
        if (pdfButton.down || pdfButton.starting) return;
        const button = type === 1 ? pdfButton : zipButton;
        const images = button.imgs || [];
        if (!images.length) {
            alert("No images were found for " + button.title.trim());
            return;
        }
        pdfButton.starting = true;
        pdfButton.down = true;
        zipButton.down = true;
        pdfButton.disabled = true;
        zipButton.disabled = true;
        try {
            await enqueueNativeBatch(type === 1 ? 3 : 2, [{
                title: String(button.title || "Chapter"),
                referrer: String(pdfButton.referrerLink || location.href),
                urls: Array.from(images).map(String),
                xformMaps: images.xformMaps || null
            }]);
            button.textContent = "Queued";
            alert("Chapter queued. Android will save it in the background.");
        } catch (error) {
            console.error("Could not queue single chapter", error);
            alert("Could not queue chapter: " + (error && error.message ? error.message : error));
        } finally {
            pdfButton.starting = false;
            pdfButton.down = false;
            zipButton.down = false;
            pdfButton.disabled = false;
            zipButton.disabled = false;
            pdfButton.textContent = "pdf";
            zipButton.textContent = "zip";
        }
        return;
    }
    if (!half && pdfButton.down) return;
    pdfButton.down = true;
    zipButton.down = true;
    if (type === 1 && pdfButton.pdf) {
        await startNativeDownload("Saving " + pdfButton.title.trim());
        try {
            await downloadFile(pdfButton.pdf, pdfButton.title.trim(), "pdf");
        } catch (error) {
            console.error("Cached PDF save failed", error);
            alert("Download failed: " + (error && error.message ? error.message : error));
        } finally {
            downloadFinished(pdfButton, zipButton);
        }
        return;
    }
    if (type === 2 && zipButton.zip) {
        await startNativeDownload("Saving " + zipButton.title.trim());
        try {
            await downloadFile(zipButton.zip, zipButton.title.trim(), "zip");
        } catch (error) {
            console.error("Cached ZIP save failed", error);
            alert("Download failed: " + (error && error.message ? error.message : error));
        } finally {
            downloadFinished(pdfButton, zipButton);
        }
        return;
    }
    pdfButton.disabled = true;
    zipButton.disabled = true;
    const button = type === 1 ? pdfButton : zipButton;
    const pagesNum = button.imgs.length;
    if (!pagesNum) {
        button.textContent = "no Images";
        alert("No images were found for " + button.title.trim());
        downloadFinished(pdfButton, zipButton, false);
        return;
    }

    // Build only the format requested. The previous implementation built both
    // a full PDF and a ZIP even when the user asked for just one of them.
    const pdfDoc = type === 1 ? await PDFDocument.create() : null;
    const stacker = pdfDoc ? createPdfStacker(pdfDoc) : null;
    let zip = null;
    const zipChunks = [];
    let zipPromise = null;
    if (type === 2) {
        zipPromise = new Promise((resolve, reject) => {
            zip = new fflate.Zip((err, data, final) => {
                if (err) reject(err);
                else {
                    zipChunks.push(data);
                    if (final) resolve(new Blob(zipChunks, { type: "application/zip" }));
                }
            });
        });
    }
    const folder = button.title.trim() + "/";
    const referrerLink = pdfButton.referrerLink;
    let fetchedCount = 0;
    await startNativeDownload("Downloading " + button.title.trim());
    prefetchImages(button.imgs, referrerLink, () => {
        fetchedCount++;
        const pct = half ? (fetchedCount * 50 / pagesNum) + 50 : fetchedCount * 100 / pagesNum;
        button.textContent = parseInt(pct, 10) + "%";
        if (window.MangaNativeBridge) {
            if (nativeDownloadSessions === 0) nativeDownloadSessions = 1;
            window.MangaNativeBridge.send("reportProgress", {
                progress: Math.min(99, Math.round(pct)),
                detail: "Downloading " + button.title.trim() + " (" + fetchedCount + "/" + pagesNum + " pages)"
            });
        }
    });

    try {
        for (let i = 1; i <= pagesNum; i++) {
            let imgUrl = button.imgs[i - 1].trim().replace(/^http:/i, "https:");
            let imageBytes = await fetchImage(imgUrl, referrerLink);
            if (button.imgs.xform) imageBytes = await button.imgs.xform(imgUrl, imageBytes);
            if (!isJPEG(imageBytes) && !isPNG(imageBytes)) imageBytes = await imageToJpeg(imageBytes);

            if (type === 2) {
                const digits = String(pagesNum).length;
                const num = String(i).padStart(digits, "0");
                const ext = isPNG(imageBytes) ? ".png" : ".jpg";
                const entry = new fflate.ZipPassThrough(folder + num + ext);
                zip.add(entry);
                entry.push(imageBytes, true);
            } else {
                // Only one decoded page is held for PDF conversion at a time.
                const embedded = isJPEG(imageBytes)
                    ? await pdfDoc.embedJpg(imageBytes)
                    : await pdfDoc.embedPng(imageBytes);
                stacker.add(embedded);
            }
            imageBytes = null;
        }

        if (type === 1) {
            stacker.flush();
            const pdfBytes = await pdfDoc.save({ useObjectStreams: true });
            pdfButton.pdf = pdfBytes;
            await downloadFile(pdfBytes, button.title.trim(), "pdf");
        } else {
            zip.end();
            const content = await zipPromise;
            zipButton.zip = content;
            await downloadFile(content, button.title.trim(), "zip");
        }
        button.textContent = "Saved";
    } catch (error) {
        console.error("Manga download failed", error);
        alert("Download failed: " + (error && error.message ? error.message : error));
        if (type === 2 && zip) {
            try { zip.terminate(); } catch (_) { }
        }
    } finally {
        // Drop chapter prefetch entries and references after success or failure.
        clearPrefetchImages(button.imgs);
        downloadFinished(pdfButton, zipButton);
    }
}

async function batchEmbedImages(pdfButtonBatch,zipButtonBatch,type,chapterList,progressBar){
    // Android owns the batch once queued; do not also run the WebView pipeline.
    if (window.MangaNativeBridge && typeof window.MangaNativeBridge.send === "function") {
        if (pdfButtonBatch.down || pdfButtonBatch.starting) return;
        pdfButtonBatch.starting = true;
        const selected = Array.from(chapterList.selectedOptions);
        if (!selected.length) { pdfButtonBatch.starting = false; alert("Select at least one chapter."); return; }
        const chapters = selected.map(ch => ({
            title:String(ch.value || ch.textContent || "Chapter"),
            referrer:String(ch.ref || location.href),
            urls:Array.from(ch.imgs || []).map(String),
            xformMaps:ch.imgs && ch.imgs.xformMaps ? ch.imgs.xformMaps : null
        }));
        try {
            await enqueueNativeBatch(type, chapters);
            // WorkManager owns the job after enqueue. Do not leave the page
            // controls permanently disabled — nothing on this page receives
            // completion events from the background worker.
            progressBar.style.display = "block";
            progressBar.style.width = "100%";
            progressBar.textContent = "Queued — continuing in the background";
            alert("Download queued. Android will continue it in the background.");
            pdfButtonBatch.down = false;
            zipButtonBatch.down = false;
            pdfButtonBatch.removeAttribute("disabled");
            zipButtonBatch.removeAttribute("disabled");
            chapterList.removeAttribute("disabled");
            setTimeout(function() {
                if (progressBar.textContent.indexOf("Queued") === 0) {
                    progressBar.style.display = "none";
                    progressBar.style.width = "0%";
                    progressBar.textContent = "0%";
                }
            }, 4000);
        } catch (error) { console.error("Native queue failed",error); alert("Could not queue download: "+(error?.message || error)); }
        finally { pdfButtonBatch.starting = false; }
        return;
    }
    // Lock synchronously before awaiting the native bridge so rapid double taps
    // cannot create duplicate foreground-service sessions.
    if (pdfButtonBatch.down || pdfButtonBatch.starting) return;
    pdfButtonBatch.starting = true;
    await startNativeDownload(type === 1 ? "Preparing combined manga PDF" :
        type === 3 ? "Downloading separate chapter PDFs" : "Downloading chapter ZIP files");
    pdfButtonBatch.starting = false;
    // PDF batch downloads are intentionally merged into ONE PDF.
    // ZIP downloads keep the original one-file-per-chapter behavior.
    if(type === 1){
        await batchCreateMergedPdf(pdfButtonBatch,zipButtonBatch,chapterList,progressBar);
        return;
    }

    pdfButtonBatch.disabled = "true";
    zipButtonBatch.disabled = "true";
    chapterList.disabled = "true";
    progressBar.style.display = "block";
    progressBar.style.width = "0%";
    progressBar.textContent = "0%";
    progressBar.failedChapters = [];
    // The duplicate-tap guard ran before the native session was started.
    pdfButtonBatch.down = true;
    zipButtonBatch.down = true;
    // array to hold function to run them as a queue
    let funQueue = [];
    let selectedChapters = chapterList.selectedOptions;
    // get all chapters images count
    let imageCount = 0;
    for(let k=0;k < selectedChapters.length;k++){
        imageCount += selectedChapters[k].imgs.length;
    }
    progressBar.imageCount = imageCount;
    progressBar.currentImageNum = 0;
    progressBar.fetchedNum = 0;
    
    for(let j=0 ;j<selectedChapters.length;j++){
        let chapter = selectedChapters[j];
        let fun;
        // get referrer link to bypass anti hot-linking
        let referrerLink = chapter.ref;
        if(type === 3){
            // Create and download one PDF for this chapter.
            fun = wrapFunction(createPdf, this, [pdfButtonBatch,zipButtonBatch,chapterList,chapter,referrerLink,progressBar,funQueue]);
        }
        else if(type === 2){
            fun = wrapFunction(createZip, this, [pdfButtonBatch,zipButtonBatch,chapterList,chapter,referrerLink,progressBar,funQueue]);
        }
        funQueue.push(fun);
    }
    // execute functions
    let count = 0;
    while (funQueue.length > 0 && count < 1) {
        (funQueue.shift())();
        count++;  
    }
}

function naturalChapterCompare(a, b) {
    const aa = String(a).trim();
    const bb = String(b).trim();

    // Compare numeric chunks as numbers: Chapter 9 < Chapter 10.
    const ax = aa.match(/\d+(?:\.\d+)?/g);
    const bx = bb.match(/\d+(?:\.\d+)?/g);

    if (ax && bx) {
        const count = Math.min(ax.length, bx.length);
        for (let i = 0; i < count; i++) {
            const an = Number(ax[i]);
            const bn = Number(bx[i]);
            if (an !== bn) {
                return an - bn;
            }
        }
        if (ax.length !== bx.length) {
            return ax.length - bx.length;
        }
    }

    // Fallback for titles without numbers.
    return aa.localeCompare(bb, undefined, { numeric: true, sensitivity: "base" });
}

async function batchCreateMergedPdf(pdfButtonBatch,zipButtonBatch,chapterList,progressBar){
    pdfButtonBatch.disabled = "true";
    zipButtonBatch.disabled = "true";
    chapterList.disabled = "true";

    // Prevent two batch downloads from running at the same time.
    if(pdfButtonBatch.down){
        chapterList.disabled = false;
        pdfButtonBatch.removeAttribute("disabled");
        zipButtonBatch.removeAttribute("disabled");
        return;
    }
    pdfButtonBatch.down = true;
    zipButtonBatch.down = true;

    // Respect the order currently displayed in the batch chapter list.
    // The batch dialog lets the user reverse that order before downloading.
    const selectedChapters = Array.from(chapterList.selectedOptions);

    progressBar.style.display = "block";
    progressBar.style.width = "0%";
    progressBar.textContent = "0%";
    progressBar.failedChapters = [];
    progressBar.currentImageNum = 0;
    progressBar.fetchedNum = 0;

    let imageCount = 0;
    for(const chapter of selectedChapters){
        imageCount += chapter.imgs.length;
    }
    progressBar.imageCount = imageCount;

    // Keeping 30+ chapters in ONE pdf-lib document can exhaust the tab's
    // memory when saving. So the output is split into several PDFs whenever
    // a part has collected about PART_LIMIT bytes of images.
    const PART_LIMIT = 60 * 1024 * 1024;
    let pdfDoc = await PDFDocument.create();
    let stacker = createPdfStacker(pdfDoc);
    let partBytes = 0;
    let partChapters = [];
    let partsSaved = 0;
    async function savePart() {
        stacker.flush();
        if (partChapters.length === 0 || pdfDoc.getPageCount() === 0) {
            return;
        }
        const pdfBytes = await pdfDoc.save();
        let filename = "Selected Chapters";
        if (partChapters.length === 1) {
            filename = partChapters[0];
        } else {
            filename = partChapters[0] + " - " + partChapters[partChapters.length-1];
        }
        await downloadFile(pdfBytes, filename, "pdf");
        partsSaved++;
        pdfDoc = await PDFDocument.create();
        stacker = createPdfStacker(pdfDoc);
        partBytes = 0;
        partChapters = [];
    }

    try {
        for(const chapter of selectedChapters){
            if (partBytes >= PART_LIMIT) {
                await savePart();
            }
            stacker.flush(); // start each chapter on a fresh page
            partChapters.push(chapter.value.trim());
            const referrerLink = chapter.ref;
            let chapterFailed = false;

            prefetchImages(chapter.imgs, referrerLink, makeFetchProgress(progressBar));
            for(let i=1; i<=chapter.imgs.length; i++){
                progressBar.currentImageNum++;

                let imgUrl = chapter.imgs[i-1].trim();
                imgUrl = imgUrl.replace("http://","https://");

                let imageBytes;
                try {
                    imageBytes = await fetchImage(imgUrl, referrerLink);
                } catch(error) {
                    console.log("Merged PDF fetch error: "+error);
                    progressBar.failedChapters.push(chapter.value.trim());
                    chapterFailed = true;
                    break;
                }
                partBytes += imageBytes.length;

                // Invoke site-specific image transform, if any.
                if(chapter.imgs.xform){
                    try {
                        imageBytes = await chapter.imgs.xform(imgUrl, imageBytes);
                    } catch(error) {
                        console.log("Merged PDF transform error: "+error);
                        progressBar.failedChapters.push(chapter.value.trim());
                        chapterFailed = true;
                        break;
                    }
                }

                // PDF-lib accepts JPEG and PNG. Convert other image formats.
                if(!isJPEG(imageBytes) && !isPNG(imageBytes)){
                    try {
                        imageBytes = await imageToJpeg(imageBytes);
                    } catch(error) {
                        console.log("Merged PDF conversion error: "+error);
                        progressBar.failedChapters.push(chapter.value.trim());
                        chapterFailed = true;
                        break;
                    }
                }

                let image;
                try {
                    image = isJPEG(imageBytes)
                        ? await pdfDoc.embedJpg(imageBytes)
                        : await pdfDoc.embedPng(imageBytes);
                } catch(error) {
                    console.log("Merged PDF embed error: "+error);
                    progressBar.failedChapters.push(chapter.value.trim());
                    chapterFailed = true;
                    break;
                }
                imageBytes = null;
                stacker.add(image);
            }

            // Continue with the next selected chapter even if this chapter failed.
            // The failed chapter is reported after the PDF is created.
            clearPrefetchImages(chapter.imgs);
            if(chapterFailed){
                stacker.discard();
                continue;
            }
        }

        // Save the last (or only) part.
        await savePart();

        batchDownloadFinished(pdfButtonBatch,zipButtonBatch,chapterList,progressBar);
        if(progressBar.failedChapters.length > 0){
            const uniqueFailed = [...new Set(progressBar.failedChapters)];
            alert("(Manga Downloader) Couldn't download chapter/s:\n"+uniqueFailed.join("\n"));
        }
    } catch(error) {
        console.log("Merged PDF error: "+error);
        alert("(Manga Downloader) Couldn't create the combined PDF. Check the console for details.");
        batchDownloadFinished(pdfButtonBatch,zipButtonBatch,chapterList,progressBar);
    }
}

async function createPdf(pdfButtonBatch,zipButtonBatch,chapterList,chapter,referrerLink,progressBar,funQueue){
    // Create a new PDFDocument
    let pdfDoc = await PDFDocument.create();
    let stacker = createPdfStacker(pdfDoc);
    let percentage;
    let errorHappened = false;
    prefetchImages(chapter.imgs, referrerLink, makeFetchProgress(progressBar));
    let i;
    for(i=1;i<=chapter.imgs.length;i++){
        progressBar.currentImageNum++;
        //get image url from links stored in button
        let imgUrl = chapter.imgs[i-1].trim();
        imgUrl = imgUrl.replace("http://","https://");
        // Fetch image bytes
        let imageBytes;
        try {
            imageBytes = await fetchImage(imgUrl, referrerLink);
        } catch (error) {
            console.log("Batch fetch error: " + error);
            progressBar.failedChapters.push(chapter.value.trim());
            errorHappened = true;
            break;
        }
        // invoke site-specific transform, if any
        if (chapter.imgs.xform) {
            try {
                imageBytes = await chapter.imgs.xform(imgUrl, imageBytes);
            } catch (error) {
                console.log("Batch transform error: " + error);
                progressBar.failedChapters.push(chapter.value.trim());
                errorHappened = true;
                break;
            }
        }
        //check image type
        if(isJPEG(imageBytes)){
            //imageType = ".jpg";
        }
        else if(isPNG(imageBytes)){
            //imageType = ".png";
        }
        else{
            // the image is not jpg or png
            // convert image to jpg
            try {
                imageBytes = await imageToJpeg(imageBytes);
            } catch (error) {
                console.log("Batch convert error: " + error);
                progressBar.failedChapters.push(chapter.value.trim());
                errorHappened = true;
                break;
            }
        }
        // Embed the image bytes
        let image;
        try {
            // Preserve source JPEG/PNG bytes and their full resolution in the PDF.
            // Only uncommon formats need conversion; use high quality and a generous
            // dimension limit for those formats.
            if (isJPEG(imageBytes)) {
                image = await pdfDoc.embedJpg(imageBytes);
            } else if (isPNG(imageBytes)) {
                image = await pdfDoc.embedPng(imageBytes);
            } else {
                const converted = await imageToJpeg(imageBytes);
                image = await pdfDoc.embedJpg(converted);
            }
        } catch (error) {
            console.log("Batch embed error: " + error);
            progressBar.failedChapters.push(chapter.value.trim());
            errorHappened = true;
            break;
        }
        imageBytes = null;
        // Stack the image onto the continuous page
        stacker.add(image);
    }
    clearPrefetchImages(chapter.imgs);
    // show the user what chapter didn't download
    if(errorHappened){
        progressBar.currentImageNum += chapter.imgs.length - i;
        pdfDoc = null;
        stacker = null;
        if(funQueue.length > 0){
            (funQueue.shift())();
        }
        if(progressBar.currentImageNum === progressBar.imageCount){
            batchDownloadFinished(pdfButtonBatch,zipButtonBatch,chapterList,progressBar);
            if(progressBar.failedChapters.length > 0){
                let str = "";
                for(let i=0;i<progressBar.failedChapters.length;i++){
                    str += progressBar.failedChapters[i] + "\n";
                }
                alert("(Manga Downloader) Couldn't download chapter/s:\n"+str);
            }
        }
        return;
    }
    stacker.flush();
    // A storage or PDF serialization error must not strand the batch UI or
    // prevent later selected chapters from being processed.
    try {
        const pdfBytes = await pdfDoc.save();
        await downloadFile(pdfBytes, chapter.value.trim(), "pdf");
    } catch (error) {
        console.log("Batch PDF save error: " + error);
        progressBar.failedChapters.push(chapter.value.trim());
    }
    if(funQueue.length > 0){
        (funQueue.shift())();
    }
    // Enable the controls after the final chapter has completed.
    if(progressBar.currentImageNum === progressBar.imageCount){
        batchDownloadFinished(pdfButtonBatch,zipButtonBatch,chapterList,progressBar);
        if(progressBar.failedChapters.length > 0){
            const uniqueFailed = [...new Set(progressBar.failedChapters)];
            alert("(Manga Downloader) Couldn't download chapter/s:\n"+uniqueFailed.join("\n"));
        }
    }
}

async function createZip(pdfButtonBatch,zipButtonBatch,chapterList,chapter,referrerLink,progressBar,funQueue){
    // Create new zip file
    let zip;
    let zipChunks = [];
    let zipPromise = new Promise((resolve, reject) => {
        zip = new fflate.Zip((err, data, final) => {
            if (err) {
                reject(err);
            } else {
                zipChunks.push(data);
                if (final) {
                    resolve(new Blob(zipChunks));
                }
            }
        });
    });
    // create a folder inside the zip file
    let folder = chapter.value.trim() + "/";
    let percentage;
    let errorHappened = false;
    prefetchImages(chapter.imgs, referrerLink, makeFetchProgress(progressBar));
    let i;
    for(i=1;i<=chapter.imgs.length;i++){
        progressBar.currentImageNum++;
        //get image url from links stored in button
        let imgUrl = chapter.imgs[i-1].trim();
        imgUrl = imgUrl.replace("http://","https://");
        // Fetch image bytes
        let imageBytes;
        try {
            imageBytes = await fetchImage(imgUrl, referrerLink);
        } catch (error) {
            console.log("Batch fetch error: " + error);
            progressBar.failedChapters.push(chapter.value.trim());
            errorHappened = true;
            break;
        }
        // invoke site-specific transform, if any
        if (chapter.imgs.xform) {
            try {
                imageBytes = await chapter.imgs.xform(imgUrl, imageBytes);
            } catch (error) {
                console.log("Batch transform error: " + error);
                progressBar.failedChapters.push(chapter.value.trim());
                errorHappened = true;
                break;
            }
        }
        // check image type
        let imageType = ".jpg";
        if(isJPEG(imageBytes)){
            imageType = ".jpg";
        }
        else if(isPNG(imageBytes)){
            imageType = ".png";
        }
        else{
            // the image is not jpg or png
            // convert image to jpg
            try {
                imageBytes = await imageToJpeg(imageBytes);
            } catch (error) {
                console.log("Batch convert error: " + error);
                progressBar.failedChapters.push(chapter.value.trim());
                errorHappened = true;
                break;
            }
        }
        // add image to folder with leading zeros
        let size = chapter.imgs.length.toString().length;
        let num = i.toString();
        while (num.length < (size || 2)) {
            num = "0" + num;
        }
        let zipFile = new fflate.ZipPassThrough(folder + num + imageType);
        zip.add(zipFile);
        zipFile.push(imageBytes, true);
    }
    clearPrefetchImages(chapter.imgs);
    if(errorHappened){
        progressBar.currentImageNum += chapter.imgs.length - i;
        try { zip.terminate(); } catch (_) { }
        if(funQueue.length > 0){
            (funQueue.shift())();
        }
        if(progressBar.currentImageNum === progressBar.imageCount){
            batchDownloadFinished(pdfButtonBatch,zipButtonBatch,chapterList,progressBar);
            if(progressBar.failedChapters.length > 0){
                let str = "";
                for(let i=0;i<progressBar.failedChapters.length;i++){
                    str += progressBar.failedChapters[i] + "\n";
                }
                alert("(Manga Downloader) Couldn't download chapter/s:\n"+str);
            }
        }
        return;
    }
    // Finish and save this chapter before starting another one.
    try {
        zip.end();
        const content = await zipPromise;
        await downloadFile(content, chapter.value.trim(), "zip");
    } catch (error) {
        console.log("Batch ZIP save error: " + error);
        progressBar.failedChapters.push(chapter.value.trim());
        try { zip.terminate(); } catch (_) { }
    }
    if(funQueue.length > 0){
        (funQueue.shift())();
    }
    // Enable the controls after the final chapter has completed.
    if(progressBar.currentImageNum === progressBar.imageCount){
        batchDownloadFinished(pdfButtonBatch,zipButtonBatch,chapterList,progressBar);
        if(progressBar.failedChapters.length > 0){
            const uniqueFailed = [...new Set(progressBar.failedChapters)];
            alert("(Manga Downloader) Couldn't download chapter/s:\n"+uniqueFailed.join("\n"));
        }
    }
}
// download bytes (Uint8Array) as file
async function downloadFile(body, filename, extension) {
    // Stream the generated file to Android in bounded chunks instead of
    // creating one huge Base64 message for large chapter PDFs or ZIP files.
    if (window.MangaNativeBridge && typeof window.MangaNativeBridge.send === "function") {
        const blob = body instanceof Blob ? body : new Blob([body]);
        const sid = String(Date.now()) + Math.random().toString(36).slice(2);
        let started = false;
        try {
            await window.MangaNativeBridge.send("saveBegin", {
                sid: sid, name: filename, extension: extension
            });
            started = true;
            // Keep WebMessage payloads below Android IPC transaction limits.
            const chunkSize = 256 * 1024;
            for (let offset = 0; offset < blob.size; offset += chunkSize) {
                const bytes = new Uint8Array(await blob.slice(offset, offset + chunkSize).arrayBuffer());
                let binary = "";
                for (let i = 0; i < bytes.length; i += 0x8000) {
                    binary += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
                }
                await window.MangaNativeBridge.send("saveChunk", {
                    sid: sid, base64: btoa(binary)
                });
            }
            await window.MangaNativeBridge.send("saveEnd", {sid: sid});
            return;
        } catch (error) {
            if (started) {
                try { await window.MangaNativeBridge.send("saveAbort", {sid: sid}); } catch (_) { }
            }
            console.error("Android save failed:", error);
            alert("Could not save the manga to Android Downloads: " + error);
            throw error;
        }
    }

    const blob = body instanceof Blob ? body : new Blob([body]);
    const fileName = `${filename}.${extension}`;
    if (navigator.msSaveBlob) {
        navigator.msSaveBlob(blob, fileName);
    } else {
        const link = document.createElement("a");
        if (link.download !== undefined) {
            const url = URL.createObjectURL(blob);
            link.setAttribute("href", url);
            link.setAttribute("download", fileName);
            link.style.visibility = "hidden";
            document.body.appendChild(link);
            link.click();
            document.body.removeChild(link);
            setTimeout(URL.revokeObjectURL, 1000, url);
        }
    }
}

function downloadFinished(pdfButton,zipButton,finishNative = true){
    if (finishNative) finishNativeDownload();
    zipButton.removeAttribute("disabled");
    zipButton.textContent = "zip";
    pdfButton.removeAttribute("disabled");
    pdfButton.textContent = "pdf";
    pdfButton.down = false;
    zipButton.down = false;
}

function batchDownloadFinished(pdfButtonBatch,zipButtonBatch,chapterList,progressBar){
    finishNativeDownload();
    pdfButtonBatch.removeAttribute("disabled");
    zipButtonBatch.removeAttribute("disabled");
    chapterList.removeAttribute("disabled");
    progressBar.style.display = "none";
    progressBar.style.width = "0%";
    progressBar.textContent = "0%";
    pdfButtonBatch.down = false;
    zipButtonBatch.down = false;
}

// run async operations in parallel
function runAsyncTaskQueue(func, argQueue, maxParallel) {
    return new Promise((resolve) => {
        let queuedCount = 0;

        function runNext() {
            if (argQueue.length > 0) {
                Promise.resolve()
                    .then(() => func(argQueue.shift()))
                    .catch(error => console.log("Queued task failed: " + error))
                    .finally(runNext);
            } else {
                queuedCount--;
                if (queuedCount === 0) resolve();
            }
        }

        while (argQueue.length > 0 && queuedCount < maxParallel) {
            queuedCount++;
            Promise.resolve()
                .then(() => func(argQueue.shift()))
                .catch(error => console.log("Queued task failed: " + error))
                .finally(runNext);
        }
    });
}
