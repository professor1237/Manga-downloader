const { PDFDocument } = PDFLib;

if (typeof browser == "undefined") {
    globalThis.browser = chrome;
}

let rateLimitHostTimes = { };

// Normalize any ArrayBuffer / TypedArray into a globalThis.Uint8Array.
// Avoid structuredClone({transfer}) with a non-ArrayBuffer: that throws.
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
// Run a fetch() through the background task if cross-origin
async function fetchTextNoRateLimit(url, ref) {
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
function createPdfStacker(pdfDoc) {
    let pending = [];
    let height = 0;
    let width = 0;
    function flush() {
        if (pending.length === 0) {
            return;
        }
        const scale = Math.min(1, PDF_MAX_PAGE_HEIGHT / height);
        const pageW = width * scale;
        const pageH = height * scale;
        const page = pdfDoc.addPage([pageW, pageH]);
        let y = pageH;
        for (const item of pending) {
            const h = item.h * scale;
            y -= h;
            page.drawImage(item.image, { x: 0, y: y, width: pageW, height: h });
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
const PREFETCH_PARALLEL = 10;
// progress bar follows images as they FINISH downloading (any order);
// the output files are still built strictly in page order afterwards.
function makeFetchProgress(progressBar) {
    return () => {
        progressBar.fetchedNum = (progressBar.fetchedNum || 0) + 1;
        const total = progressBar.imageCount;
        const pct = total ? Math.min(100, (progressBar.fetchedNum * 100) / total) : 100;
        progressBar.style.width = pct.toFixed(2) + "%";
        progressBar.textContent = pct.toFixed(2) + "%";
    };
}
function prefetchImages(urls, ref, onDone) {
    const queue = [];
    for (let raw of urls) {
        let u = raw.trim().replace("http://", "https://");
        if (imagePrefetchCache.has(u)) {
            continue;
        }
        let deferred = {};
        deferred.promise = new Promise((resolve, reject) => {
            deferred.resolve = resolve;
            deferred.reject = reject;
        });
        deferred.promise.catch(() => {}); // avoid unhandled rejection warnings
        imagePrefetchCache.set(u, deferred.promise);
        queue.push([u, deferred]);
    }
    let next = 0;
    async function worker() {
        while (next < queue.length) {
            const [u, deferred] = queue[next++];
            let lastErr = null;
            let bytes = null;
            // up to 4 attempts so a slow/flaky image is not lost
            for (let attempt = 0; attempt < 4 && bytes === null; attempt++) {
                try {
                    const got = await Promise.race([
                        rateLimitWrapper(fetchImageNoRateLimit, u, ref),
                        new Promise((_, rej) => setTimeout(() => rej("timeout"), 60000))
                    ]);
                    if (!got || got.length === 0) {
                        throw "empty image";
                    }
                    bytes = got;
                } catch (e) {
                    lastErr = e;
                    if (e === "PERMISSION_FAILURE" || e === "PERMISSION_OK") {
                        break; // user already saw the permission dialog, do not spam it
                    }
                    await new Promise(r => setTimeout(r, 700 * (attempt + 1)));
                }
            }
            if (bytes !== null) {
                deferred.resolve(bytes);
                if (onDone) {
                    try { onDone(); } catch (e) { console.log(e); }
                }
            } else {
                deferred.reject(lastErr);
            }
        }
    }
    for (let k = 0; k < PREFETCH_PARALLEL; k++) {
        worker();
    }
}
async function fetchImage(url, ref) {
    if (imagePrefetchCache.has(url)) {
        const p = imagePrefetchCache.get(url);
        imagePrefetchCache.delete(url);
        return p;
    }
    return rateLimitWrapper(fetchImageNoRateLimit, url, ref);
}
// make pdf/zip from images stored in a button
async function embedImages(pdfButton,zipButton,type,half=false){
    // check if currently downloading
    if(!half && pdfButton.down){
        pdfButton.disabled = "true";
        zipButton.disabled = "true";
        return;
    }
    pdfButton.down = true;
    zipButton.down = true;
    // check if the user already downloaded this chapter
    if(type === 1 && pdfButton.pdf){
        downloadFile(pdfButton.pdf,pdfButton.title.trim(),"pdf");
        downloadFinished(pdfButton,zipButton);
        return;
    }
    if(type === 2 && zipButton.zip){
        downloadFile(zipButton.zip,zipButton.title.trim(),"zip");
        downloadFinished(pdfButton,zipButton);
        return;
    }
    pdfButton.disabled = "true";
    zipButton.disabled = "true";
    let button;
    if(type === 1){
        button = pdfButton;
    }
    if(type === 2){
        button = zipButton;
    }
    let pagesNum = button.imgs.length;
    // check if button has images
    if(pagesNum === 0 ){
        button.textContent = "no Images";
        alert("check if ("+button.title.trim()+") has images.\n"
                +"-if there are images.(reload this page)\n"
                +"-if no images.(image are not include them)");
        downloadFinished(pdfButton,zipButton);
        return;
    }
    // Create a new PDFDocument
    let pdfDoc = await PDFDocument.create();
    let stacker = createPdfStacker(pdfDoc);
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
    let folder = button.title.trim() + "/";
    let percentage = "";
    // get referrer link to bypass anti hot-linking
    let referrerLink = pdfButton.referrerLink;
    let fetchedCount = 0;
    prefetchImages(button.imgs, referrerLink, () => {
        fetchedCount++;
        const pct = half === true ? ((fetchedCount * 50) / pagesNum) + 50 : (fetchedCount * 100) / pagesNum;
        button.textContent = parseInt(pct) + "%";
    });
    for(let i=1;i<=pagesNum;i++){
        // changing button text to visualize process
        //get image url from links stored in button
        let imgUrl = button.imgs[i-1].trim();
        imgUrl = imgUrl.replace("http://","https://");
        // Fetch image bytes
        let imageBytes;
        try {
            imageBytes = await fetchImage(imgUrl, referrerLink);
        } catch (e) {
            console.log("Fetch image error: "+e);
            alert("(Manga Downloader) Can't fetch image.\n"+imgUrl);
            downloadFinished(pdfButton,zipButton);
            return;
        }
        // invoke site-specific transform, if any
        if (button.imgs.xform) {
            try {
                imageBytes = await button.imgs.xform(imgUrl, imageBytes);
            } catch (error) {
                alert("(Manga Downloader) Couldn't transform Image: " + error);
                downloadFinished(pdfButton,zipButton);
                return;
            }
        }
        // find image type, if not a jpeg or png convert it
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
                alert("(Manga Downloader) Couldn't convert Image.\n"+imgUrl);
                downloadFinished(pdfButton,zipButton);
                return;
            }
        }
        // add image to folder with leading zeros
        let size = pagesNum.toString().length;
        let num = i.toString();
        while (num.length < (size || 2)) {
            num = "0" + num;
        }
        let zipFile = new fflate.ZipPassThrough(folder + num + imageType);
        zip.add(zipFile);
        zipFile.push(imageBytes, true);
        // Embed the image bytes
        let image;
        try {
            image = await pdfDoc.embedJpg(imageBytes);
        } catch (error) {
            try {
                image = await pdfDoc.embedPng(imageBytes);
            } catch (error) {
                alert("Try this:\n"
                        +"\t-Try to reload the page.\n"
                        +"\t-check if all images loads (some images url can be broken)\n"
                        +"\t-load the chapter in new tab (wait for the images to load).\n"
                        +"\t-try change the server(if exist)\n"
                        +"(Manga Downloader)");
                        downloadFinished(pdfButton,zipButton);
                return;
            }
        }
        // Stack the image onto the continuous page
        stacker.add(image);
    }
    stacker.flush();
    // Serialize the PDFDocument to bytes (a Uint8Array)
    let pdfBytes = await pdfDoc.save();
    // store pdf in button for reDownload
    pdfButton.pdf = pdfBytes;
    if(type === 1){
        // Trigger the browser to download the PDF document
        downloadFile(pdfBytes,button.title.trim(),"pdf");
    }
    // generate zip folder to download
    zip.end();
    await zipPromise.then(function(content) {
        // store zip in button for reDownload
        zipButton.zip = content;
        if(type === 2){
            downloadFile(content,button.title.trim(),"zip");
        }
    }, function(error) {
        // probably not very useful, but better than silence:
        alert("Internal error making ZIP file: "+error);
    });
    // enable the button after process is finished
    downloadFinished(pdfButton,zipButton);
}

async function batchEmbedImages(pdfButtonBatch,zipButtonBatch,type,chapterList,progressBar){
    if (window.MangaNativeBridge && typeof window.MangaNativeBridge.send === "function") {
        const selected = Array.from(chapterList.selectedOptions);
        if (type === 1 && typeof naturalChapterCompare === "function") selected.sort((a, b) => naturalChapterCompare(a.value, b.value));
        if (!selected.length) return;
        const nativeChapters = selected.map(ch => ({
            title: String(ch.title || ch.value || "Chapter").slice(0, 120),
            referrer: String(ch.ref || location.href),
            urls: Array.from(ch.imgs || []).map(u => String(u))
        }));
        const mode = type === 2 ? 2 : (type === 3 ? 3 : 1);
        pdfButtonBatch.disabled = true; zipButtonBatch.disabled = true; chapterList.disabled = true;
        progressBar.style.display = "block"; progressBar.textContent = "Queuing native background download…";
        try {
            await window.MangaNativeBridge.send("enqueueBatch", {mode: mode, chapters: nativeChapters});
            progressBar.textContent = "Queued — continues in background"; progressBar.style.width = "100%";
        } catch (error) {
            alert("Could not start background download: " + error.message);
            pdfButtonBatch.disabled = false; zipButtonBatch.disabled = false; chapterList.disabled = false;
            progressBar.style.display = "none";
        }
        return;
    }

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
    // check if user currently downloading 
    if(pdfButtonBatch.down){
        return;
    }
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
    
    for(let j=selectedChapters.length-1 ;j>=0;j--){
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
    while (funQueue.length > 0 && count < 5) {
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

    // selectedOptions follows the order of the <option> elements, not the
    // order in which the user selected them. Manga sites commonly list
    // chapters newest-first (10, 9, 8 ...), so that could put chapters in
    // the wrong order in the merged PDF. Sort selected chapters naturally
    // by their displayed chapter/title number before adding pages.
    const selectedChapters = Array.from(chapterList.selectedOptions);
    selectedChapters.sort((a, b) => naturalChapterCompare(a.value, b.value));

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
    const PART_LIMIT = 300 * 1024 * 1024;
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
        downloadFile(pdfBytes, filename, "pdf");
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
                    image = await pdfDoc.embedJpg(imageBytes);
                } catch(error) {
                    try {
                        image = await pdfDoc.embedPng(imageBytes);
                    } catch(error) {
                        console.log("Merged PDF embed error: "+error);
                        progressBar.failedChapters.push(chapter.value.trim());
                        chapterFailed = true;
                        break;
                    }
                }

                stacker.add(image);
            }

            // Continue with the next selected chapter even if this chapter failed.
            // The failed chapter is reported after the PDF is created.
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
            image = await pdfDoc.embedJpg(imageBytes);
        } catch (error) {
            try {
                image = await pdfDoc.embedPng(imageBytes);
            } catch (error) {
                console.log("Batch embed error: " + error);
                progressBar.failedChapters.push(chapter.value.trim());
                errorHappened = true;
                break;
            }
        }
        // Stack the image onto the continuous page
        stacker.add(image);
    }
    // show the user what chapter didn't download
    if(errorHappened){
        progressBar.currentImageNum += chapter.imgs.length - i;
        // A failed chapter must not stop the remaining selected chapters.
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
    // call next function in queue
    if(funQueue.length > 0){
        (funQueue.shift())();
    }
    stacker.flush();
    // Serialize the PDFDocument to bytes (a Uint8Array)
    let pdfBytes = await pdfDoc.save();
    // Trigger the browser to download the PDF document
    downloadFile(pdfBytes,chapter.value.trim(),"pdf");
    // enable the button after process is finished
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
    if(errorHappened){
        progressBar.currentImageNum += chapter.imgs.length - i;
        try { zip.terminate(); } catch (_) { }
        // Continue with the next chapter even when this ZIP could not be completed.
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
    // call next function in queue
    if(funQueue.length > 0){
        (funQueue.shift())();
    }
    // generate zip folder to download
    zip.end();
    await zipPromise.then(function(content) {
        downloadFile(content,chapter.value.trim(),"zip");
    });
    // enable the button after process is finished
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
}
// download bytes (Uint8Array) as file
function downloadFile(body, filename, extension) {
    const blob = new Blob([body]);
    const fileName = `${filename}.${extension}`;
    if (navigator.msSaveBlob) {
      // IE 10+
      navigator.msSaveBlob(blob, fileName);
    } else {
      const link = document.createElement('a');
      // Browsers that support HTML5 download attribute
      if (link.download !== undefined) {
        const url = URL.createObjectURL(blob);
        link.setAttribute('href', url);
        link.setAttribute('download', fileName);
        link.style.visibility = 'hidden';
        document.body.appendChild(link);
        link.click();
        document.body.removeChild(link);
        setTimeout(URL.revokeObjectURL, 0, url);
      }
    }
}

function downloadFinished(pdfButton,zipButton){
    zipButton.removeAttribute("disabled");
    zipButton.textContent = "zip";
    pdfButton.removeAttribute("disabled");
    pdfButton.textContent = "pdf";
    pdfButton.down = false;
    zipButton.down = false;
}

function batchDownloadFinished(pdfButtonBatch,zipButtonBatch,chapterList,progressBar){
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
