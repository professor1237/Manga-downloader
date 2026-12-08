function mangafireF() {
    let templateFuncs = {};
    let isChapterList = false;
    let chapterObserver = null;

    // Prefer the number after "Chapter"/"Ch." so labels such as
    // "Vol 3 Chapter 21" sort by chapter 21, not volume 3. Falls back to the
    // first number, and sorts unnumbered rows last.
    function parseChapterNumber(title) {
        const text = String(title || "");
        const chapterMatch = text.match(/\b(?:chapter|chap|ch)\.?\s*(\d+(?:\.\d+)?)/i);
        if (chapterMatch) return Number(chapterMatch[1]);
        const anyMatch = text.match(/(\d+(?:\.\d+)?)/);
        return anyMatch ? Number(anyMatch[1]) : Number.NEGATIVE_INFINITY;
    }

    // Descending order; avoids NaN when both rows have no number.
    function compareChapterNumbersDesc(a, b) {
        if (a === b) return 0;
        return b - a;
    }

    function getChapterList() {
        const firstChapter = document.querySelector(".chapter a.chapter__num");
        return firstChapter ? firstChapter.closest(".chapter-list, .chapters-list, .chapter-list__list, .chapters") ||
            firstChapter.parentElement.parentElement : null;
    }

    // MangaFire paginates chapter rows (five chapters per page on some titles).
    // Walk the site's own Next button and build one combined chapter collection
    // before the shared downloader creates its batch list.
    templateFuncs.waitChaptersLoaded = async function() {
        const pagination = document.querySelector("nav.pagination");
        if (!pagination) return true;

        const all = new Map();
        const collectCurrentPage = () => {
            document.querySelectorAll(".chapters__list .chapter a.chapter__num, .chapter a.chapter__num").forEach((link) => {
                const rawHref = link.getAttribute("href");
                if (!rawHref) return;
                const href = new URL(rawHref, window.location.href).href;
                const label = link.querySelector(".chapter__label");
                const title = (label ? label.textContent : link.textContent).trim().replace(/\s+/g, " ");
                if (!all.has(href)) all.set(href, { href, title });
            });
        };
        const activePage = () => document.querySelector("nav.pagination button[aria-current='page']")?.textContent.trim() || "";
        const pageSignature = () => Array.from(document.querySelectorAll(".chapters__list .chapter a.chapter__num, .chapter a.chapter__num"))
            .map(link => link.getAttribute("href") || "").join("|");

        // Install observers BEFORE clicking: React may update aria-current
        // synchronously during click, which the old implementation missed.
        const clickAndWaitForPage = (button) => new Promise((resolve) => {
            if (!button || button.disabled || button.getAttribute("aria-disabled") === "true") {
                resolve(false);
                return;
            }
            const oldPage = activePage();
            const oldSignature = pageSignature();
            let done = false;
            let observer;
            const finish = (changed) => {
                if (done) return;
                done = true;
                if (observer) observer.disconnect();
                clearTimeout(timeout);
                resolve(changed);
            };
            observer = new MutationObserver(() => {
                if (activePage() !== oldPage || pageSignature() !== oldSignature) finish(true);
            });
            observer.observe(document.documentElement, {
                childList: true, subtree: true, attributes: true,
                attributeFilter: ["aria-current", "disabled", "aria-disabled"]
            });
            const timeout = setTimeout(() => finish(
                activePage() !== oldPage || pageSignature() !== oldSignature
            ), 10000);
            button.click();
        });

        // Always begin at the first chapter page, regardless of where the
        // reader left the series page. On later pages MangaFire may show only
        // a small window of page numbers, so walk Previous until page 1 appears.
        const goToFirstPage = async () => {
            let guard = 0;
            while (activePage() !== "1" && guard++ < 200) {
                const first = Array.from(document.querySelectorAll("nav.pagination button.pagination__page"))
                    .find(button => button.textContent.trim() === "1");
                // If clicking "1" did not change the page, fall through to the
                // Previous button instead of re-clicking (and waiting 10s) forever.
                if (first && await clickAndWaitForPage(first)) continue;
                const previous = document.querySelector("nav.pagination button[aria-label='Previous page']");
                if (!previous || previous.disabled || previous.getAttribute("aria-disabled") === "true") break;
                if (!await clickAndWaitForPage(previous)) break;
            }
            return activePage() === "1";
        };

        if (!await goToFirstPage()) {
            console.warn("MangaFire: could not return pagination to page 1 before collecting chapters");
        }
        collectCurrentPage();
        let pageGuard = 0;
        while (pageGuard++ < 200) {
            const next = document.querySelector("nav.pagination button[aria-label='Next page']");
            if (!next || next.disabled || next.getAttribute("aria-disabled") === "true") break;
            const changed = await clickAndWaitForPage(next);
            if (!changed) break;
            collectCurrentPage();
        }

        // Return the site's chapter list to page 1 after collecting every page.
        await goToFirstPage();

        // Keep every distinct chapter URL (including language/official editions).
        // The site's language dropdown remains untouched; the user's selected
        // language is what the paginated list supplies.
        let holder = document.querySelector("#md-mangafire-all-chapters");
        if (holder) holder.remove();
        holder = document.createElement("div");
        holder.id = "md-mangafire-all-chapters";
        holder.style.cssText = "position:absolute;left:-100000px;top:0;width:1px;height:1px;overflow:hidden";
        const sortedChapters = Array.from(all.values()).sort((a, b) =>
            compareChapterNumbersDesc(parseChapterNumber(a.title), parseChapterNumber(b.title)));
        for (const item of sortedChapters) {
            const row = document.createElement("div");
            row.className = "chapter";
            const link = document.createElement("a");
            link.className = "chapter__num";
            link.href = item.href;
            const label = document.createElement("span");
            label.className = "chapter__label";
            label.textContent = item.title;
            link.appendChild(label);
            row.appendChild(link);
            holder.appendChild(row);
        }
        document.body.appendChild(holder);
        return all.size > 0;
    };

    templateFuncs.isChapterListPage = function() {
        isChapterList = document.querySelector(".chapter a.chapter__num") !== null;
        return isChapterList;
    };

    templateFuncs.getChapterElems = function(addRowsCallback) {
        const chapterList = getChapterList();
        const batchButton = document.querySelector("button#md-batch-download-button");
        if (batchButton) batchButton.classList.add("md-download-button");

        if (chapterObserver) chapterObserver.disconnect();
        const observer = new MutationObserver((records) => {
            let changed = false;
            let removed = false;
            for (const record of records) {
                for (const node of record.addedNodes) {
                    if (node.nodeType === Node.ELEMENT_NODE &&
                        (node.matches(".chapter") || node.querySelector(".chapter a.chapter__num"))) {
                        changed = true;
                    }
                }
                for (const node of record.removedNodes) {
                    if (node.nodeType === Node.ELEMENT_NODE &&
                        (node.matches(".chapter") || node.querySelector(".chapter a.chapter__num"))) {
                        changed = true;
                        removed = true;
                    }
                }
            }
            if (changed) {
                addRowsCallback(
                    removed
                        ? document.querySelectorAll(".chapter a.chapter__num")
                        : Array.from(records).flatMap(record =>
                            Array.from(record.addedNodes).flatMap(node => {
                                if (node.nodeType !== Node.ELEMENT_NODE) return [];
                                if (node.matches(".chapter")) {
                                    const link = node.querySelector("a.chapter__num");
                                    return link ? [link] : [];
                                }
                                return Array.from(node.querySelectorAll(".chapter a.chapter__num"));
                            })
                        ),
                    removed
                );
            }
        });
        chapterObserver = observer;
        if (chapterList) observer.observe(chapterList, { childList: true, subtree: true });
        const collectedRows = Array.from(document.querySelectorAll("#md-mangafire-all-chapters a.chapter__num"));
        // Once the complete paginated collection exists, use it exclusively.
        // Mixing it with the live page rows can re-introduce the page that was
        // open when scanning began and disturb the batch selector's order.
        const sourceRows = collectedRows.length
            ? collectedRows
            : Array.from(document.querySelectorAll(".chapters__list .chapter a.chapter__num, .chapter a.chapter__num"));
        const chapterNumber = (link) => {
            const label = link.querySelector(".chapter__label");
            return parseChapterNumber((label ? label.textContent : link.textContent).trim());
        };
        return sourceRows.slice().sort((a, b) => compareChapterNumbersDesc(chapterNumber(a), chapterNumber(b)));
    };

    templateFuncs.insertNote = function(note) {
        const firstChapter = document.querySelector(".chapter a.chapter__num");
        const row = firstChapter && firstChapter.closest(".chapter");
        const container = row && row.parentElement;
        if (container && container.parentElement) {
            container.parentElement.insertBefore(note, container);
        } else if (row && row.parentElement) {
            row.parentElement.insertBefore(note, row);
        } else {
            document.body.insertBefore(note, document.body.firstChild);
        }
    };

    templateFuncs.processChapterElem = function(elem, pdfButton, zipButton) {
        pdfButton.classList.add("md-download-button");
        zipButton.classList.add("md-download-button");
        const link = new URL(elem.getAttribute("href"), window.location.href).href;
        const label = elem.querySelector(".chapter__label");
        const title = (label ? label.textContent : elem.textContent).trim().replace(/\s+/g, " ");
        elem.before(pdfButton, zipButton);
        return [link, title];
    };

    // Current MangaFire reader pages render their page images in the DOM.
    // Read those images from a same-origin hidden chapter frame instead of
    // relying on the older postMessage image-list endpoint.
    //
    // The scan only needs each page's URL (the Android worker downloads the
    // files itself), so it does not wait for every image to finish loading:
    // an image that already has its real URL is accepted as soon as that URL
    // matches the origin/folder of an image that has fully loaded. Pages the
    // reader's lazy loader has not produced yet are requested one by one.
    function getReaderImageUrls(chapterUrl, reportProgress) {
        return new Promise((resolve, reject) => {
            const iframe = document.createElement("iframe");
            // Keep a real viewport so IntersectionObserver and native lazy-loading work.
            iframe.style.cssText = "position:fixed;left:0;top:0;width:100vw;height:100vh;opacity:0;pointer-events:none;z-index:-1;border:0";
            let observer = null;
            let detachListeners = null;
            let finished = false;
            let generation = 0;
            const startedAt = Date.now();
            let lastProgressAt = startedAt;
            // Give up only when nothing new has appeared for a while (slow
            // networks are fine) or when a single chapter takes unreasonably long.
            const IDLE_LIMIT_MS = 60000;
            const TOTAL_LIMIT_MS = 600000;
            const watchdog = setInterval(() => {
                const now = Date.now();
                if (now - lastProgressAt > IDLE_LIMIT_MS) {
                    finish(new Error("Timed out scanning MangaFire reader pages"));
                } else if (now - startedAt > TOTAL_LIMIT_MS) {
                    finish(new Error("Scanning MangaFire reader pages took too long"));
                }
            }, 2000);

            // Page number -> URL, split by whether the image has finished loading.
            const loaded = new Map();
            const pending = new Map();
            const pageKeys = new WeakMap();
            let expectedCount = 0;
            let countFromLabel = false;
            let bestCount = 0;

            function finish(error, urls) {
                if (finished) return;
                finished = true;
                clearInterval(watchdog);
                if (observer) observer.disconnect();
                if (detachListeners) detachListeners();
                if (iframe.parentNode) iframe.parentNode.removeChild(iframe);
                if (error) reject(error);
                else resolve(urls);
            }

            function imageUrl(img, baseUrl) {
                if (!img) return "";
                for (const value of [img.currentSrc, img.getAttribute("src"), img.getAttribute("data-src"), img.getAttribute("data-lazy-src")]) {
                    if (value && !value.startsWith("data:") && !value.startsWith("blob:")) {
                        try { return new URL(value, baseUrl).href; } catch (error) {}
                    }
                }
                return "";
            }

            function isLoaded(img) {
                return !!img && img.complete && img.naturalWidth > 0;
            }

            // Loaded pages, plus still-loading pages whose URL lives on the same
            // origin and top-level folder as a loaded page (so a spinner or
            // placeholder image is never mistaken for a real page).
            function trustedUrls() {
                const result = new Map(loaded);
                let reference = null;
                for (const url of loaded.values()) {
                    try {
                        const parsed = new URL(url);
                        reference = { origin: parsed.origin, dir: parsed.pathname.split("/")[1] || "" };
                        break;
                    } catch (error) {}
                }
                if (reference) {
                    for (const [key, url] of pending) {
                        if (result.has(key)) continue;
                        try {
                            const parsed = new URL(url);
                            if (parsed.origin === reference.origin && (parsed.pathname.split("/")[1] || "") === reference.dir) {
                                result.set(key, url);
                            }
                        } catch (error) {}
                    }
                }
                return result;
            }

            function isComplete() {
                // Without the reader's "of N" label the count is only the number of
                // placeholders rendered so far, so never stop early on it.
                return countFromLabel && expectedCount > 0 && trustedUrls().size >= expectedCount;
            }

            function collect(doc) {
                const pageNodes = Array.from(doc.querySelectorAll(".reader-page"));
                const progress = doc.querySelector(".reader-progress[aria-label]");
                const progressMatch = progress && progress.getAttribute("aria-label").match(/\bof\s+(\d+)\b/i);
                const labelCount = progressMatch ? Number(progressMatch[1]) : 0;
                countFromLabel = labelCount > 0;
                expectedCount = countFromLabel ? labelCount : Math.max(expectedCount, pageNodes.length);

                for (const page of pageNodes) {
                    const img = page.querySelector("img.reader-page__image");
                    const url = imageUrl(img, chapterUrl);
                    if (!url) continue;
                    let key = pageKeys.get(page);
                    if (key === undefined) {
                        const rawIndex = page.getAttribute("data-index");
                        const index = rawIndex === null ? Number.NaN : Number(rawIndex);
                        const alt = img.getAttribute("alt") || "";
                        const altMatch = alt.match(/\bpage\s*(\d+)\b/i);
                        key = Number.isFinite(index) ? index + 1 : (altMatch ? Number(altMatch[1]) : loaded.size + pending.size + 1);
                        pageKeys.set(page, key);
                    }
                    if (isLoaded(img)) {
                        loaded.set(key, url);
                        pending.delete(key);
                    } else if (!loaded.has(key)) {
                        pending.set(key, url);
                    }
                }

                const count = trustedUrls().size;
                if (count > bestCount) {
                    bestCount = count;
                    lastProgressAt = Date.now();
                }
                if (reportProgress) {
                    const denominator = expectedCount > 0 ? expectedCount : pageNodes.length;
                    reportProgress(denominator > 0 ? Math.min(0.99, bestCount / denominator) : 0);
                }
            }

            iframe.addEventListener("load", async () => {
                const myGeneration = ++generation;
                let doc, win;
                try {
                    doc = iframe.contentDocument;
                    win = iframe.contentWindow;
                    if (!doc || !doc.documentElement || !win) {
                        finish(new Error("Could not inspect MangaFire reader"));
                        return;
                    }
                } catch (error) {
                    finish(error);
                    return;
                }

                const stale = () => finished || myGeneration !== generation;
                const wait = (ms) => new Promise(r => setTimeout(r, ms));
                const docHeight = () => Math.max(doc.documentElement.scrollHeight, doc.body ? doc.body.scrollHeight : 0);

                if (observer) observer.disconnect();
                if (detachListeners) detachListeners();
                observer = new MutationObserver(() => collect(doc));
                observer.observe(doc.documentElement, {
                    childList: true,
                    subtree: true,
                    attributes: true,
                    attributeFilter: ["src", "data-src", "data-lazy-src", "class"]
                });
                // An image finishing its download changes no attribute, so the
                // observer above misses it. Load/error events do not bubble, so
                // listen in the capture phase to record pages the moment they land.
                const onImageEvent = () => { if (!finished) collect(doc); };
                doc.addEventListener("load", onImageEvent, true);
                doc.addEventListener("error", onImageEvent, true);
                detachListeners = () => {
                    try {
                        doc.removeEventListener("load", onImageEvent, true);
                        doc.removeEventListener("error", onImageEvent, true);
                    } catch (error) {}
                };

                // The reader pre-creates .reader-page placeholders, but only
                // inserts each image as that page approaches the viewport.
                // Walk the chapter once from top to bottom.
                async function sweepDown() {
                    win.scrollTo(0, 0);
                    await wait(120);
                    let guard = 0;
                    while (!stale() && guard++ < 600) {
                        collect(doc);
                        if (isComplete()) return;
                        const viewport = Math.max(400, win.innerHeight || 800);
                        const height = docHeight();
                        const maxY = Math.max(0, height - viewport);
                        const currentY = win.scrollY || doc.documentElement.scrollTop || 0;
                        if (currentY >= maxY - 8) {
                            // At the bottom: let late images land, and leave once
                            // the layout has stopped growing.
                            await wait(180);
                            collect(doc);
                            if (docHeight() === height) return;
                            continue;
                        }
                        // A larger overlap still triggers the reader's near-viewport
                        // lazy loader, while avoiding hundreds of tiny scroll steps.
                        win.scrollTo(0, Math.min(currentY + Math.floor(viewport * 1.3), maxY));
                        await wait(110);
                    }
                }

                function missingKeys() {
                    const have = trustedUrls();
                    const missing = [];
                    for (let key = 1; key <= expectedCount; key++) {
                        if (!have.has(key)) missing.push(key);
                    }
                    return missing;
                }

                function pageNodeFor(key) {
                    return doc.querySelector('.reader-page[data-index="' + (key - 1) + '"]') ||
                        Array.from(doc.querySelectorAll(".reader-page"))[key - 1] || null;
                }

                // A fast scroll can step over a page the lazy loader never got to
                // create. Bring each missing page into view directly instead of
                // failing the whole chapter.
                async function fillMissing() {
                    for (let round = 0; round < 4 && !stale(); round++) {
                        collect(doc);
                        const missing = missingKeys();
                        if (!missing.length) return;
                        const before = trustedUrls().size;
                        for (const key of missing) {
                            if (stale()) return;
                            const node = pageNodeFor(key);
                            if (node) {
                                node.scrollIntoView({ block: "center" });
                            } else {
                                const ratio = (key - 1) / Math.max(1, expectedCount);
                                win.scrollTo(0, Math.max(0, Math.floor(ratio * docHeight()) - 100));
                            }
                            const hardLimit = Date.now() + 2500;
                            let deadline = Date.now() + 400;
                            while (!stale() && Date.now() < Math.min(deadline, hardLimit)) {
                                await wait(100);
                                collect(doc);
                                if (trustedUrls().has(key)) break;
                                // The image was requested: give a slow network time.
                                const img = node && node.querySelector("img.reader-page__image");
                                if (img && imageUrl(img, chapterUrl)) deadline = hardLimit;
                            }
                        }
                        if (trustedUrls().size <= before) return;
                    }
                }

                for (let attempt = 0; attempt < 2 && !stale(); attempt++) {
                    await sweepDown();
                    if (stale() || isComplete()) break;
                    await fillMissing();
                    if (stale() || isComplete()) break;
                }
                if (stale()) return;

                collect(doc);
                const entries = Array.from(trustedUrls().entries()).sort((a, b) => a[0] - b[0]);
                const urls = entries.map(entry => entry[1]);
                if (!urls.length) {
                    finish(new Error("No MangaFire reader images were found"));
                } else if (expectedCount > 0 && urls.length < expectedCount) {
                    finish(new Error("MangaFire loaded " + urls.length + " of " + expectedCount + " pages; refusing to start an incomplete download"));
                } else {
                    finish(null, urls);
                }
            });

            iframe.src = new URL(chapterUrl, window.location.href).href;
            document.body.appendChild(iframe);
        });
    }

    // Scanning runs inside the page, which Android only keeps rendering while
    // the screen is on. Ask the app to keep the screen awake for the duration.
    let activeScans = 0;
    function setScanActive(active) {
        if (!window.MangaNativeBridge || typeof window.MangaNativeBridge.send !== "function") return;
        try {
            window.MangaNativeBridge.send("scanActive", { active: active }).catch(() => {});
        } catch (error) {}
    }
    templateFuncs.getChapterImageUrls = function(chapterUrl, buttonGroup, reportProgress) {
        reportProgress(0);
        activeScans++;
        // Sent at every scan start so the app's safety timeout is renewed.
        setScanActive(true);
        return getReaderImageUrls(chapterUrl, reportProgress).then((urls) => {
            reportProgress(1);
            return urls;
        }).finally(() => {
            activeScans = Math.max(0, activeScans - 1);
            if (activeScans === 0) setScanActive(false);
        });
    };

    templateF(templateFuncs);

    // MangaFire is a client-rendered SPA. Watch the document, not only the
    // old #app-root node, so chapter rows added after page-finished are found.
    let lastUrl = window.location.href;
    let scheduled = false;
    const observer = new MutationObserver(() => {
        if (window.location.href !== lastUrl) {
            lastUrl = window.location.href;
            isChapterList = false;
        }
        if (!scheduled && !document.querySelector("button#md-batch-download-button") &&
            templateFuncs.isChapterListPage()) {
            scheduled = true;
            setTimeout(() => {
                scheduled = false;
                if (!document.querySelector("button#md-batch-download-button")) templateF(templateFuncs);
            }, 100);
        }
    });
    if (document.documentElement) observer.observe(document.documentElement, { childList: true, subtree: true });
    window.addEventListener("popstate", () => {
        lastUrl = window.location.href;
        isChapterList = false;
        setTimeout(() => templateF(templateFuncs), 100);
    });
}
