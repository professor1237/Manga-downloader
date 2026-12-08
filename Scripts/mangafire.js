function mangafireF() {
    let templateFuncs = {};
    let isChapterList = false;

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
                if (first) {
                    await clickAndWaitForPage(first);
                    continue;
                }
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
        const chapterNumber = (title) => {
            const match = title.match(/(?:ch(?:apter)?\.?\s*)?(\d+(?:\.\d+)?)/i);
            return match ? Number(match[1]) : Number.NEGATIVE_INFINITY;
        };
        const sortedChapters = Array.from(all.values()).sort((a, b) => chapterNumber(b.title) - chapterNumber(a.title));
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
            const title = (label ? label.textContent : link.textContent).trim();
            const match = title.match(/(?:ch(?:apter)?\.?\s*)?(\d+(?:\.\d+)?)/i);
            return match ? Number(match[1]) : Number.NEGATIVE_INFINITY;
        };
        return sourceRows.slice().sort((a, b) => chapterNumber(b) - chapterNumber(a));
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
    function getReaderImageUrls(chapterUrl, reportProgress) {
        return new Promise((resolve, reject) => {
            const iframe = document.createElement("iframe");
            // Keep a real viewport so IntersectionObserver and native lazy-loading work.
            iframe.style.cssText = "position:fixed;left:0;top:0;width:100vw;height:100vh;opacity:0;pointer-events:none;z-index:-1;border:0";
            let observer = null;
            let finished = false;
            const timeout = setTimeout(() => finish(new Error("Timed out scanning MangaFire reader pages")), 180000);
            const pages = new Map();
            let expectedCount = 0;

            function finish(error, urls) {
                if (finished) return;
                finished = true;
                clearTimeout(timeout);
                if (observer) observer.disconnect();
                if (iframe.parentNode) iframe.parentNode.removeChild(iframe);
                if (error) reject(error);
                else resolve(urls);
            }

            function imageUrl(img, baseUrl) {
                if (!img || !img.complete || img.naturalWidth <= 0) return "";
                for (const value of [img.currentSrc, img.getAttribute("src"), img.getAttribute("data-src"), img.getAttribute("data-lazy-src")]) {
                    if (value && !value.startsWith("data:") && !value.startsWith("blob:")) {
                        try { return new URL(value, baseUrl).href; } catch (error) {}
                    }
                }
                return "";
            }

            function collect(doc) {
                const pageNodes = Array.from(doc.querySelectorAll(".reader-page"));
                const progress = doc.querySelector(".reader-progress[aria-label]");
                const progressMatch = progress && progress.getAttribute("aria-label").match(/\bof\s+(\d+)\b/i);
                expectedCount = progressMatch ? Number(progressMatch[1]) : pageNodes.length;

                for (const page of pageNodes) {
                    const img = page.querySelector("img.reader-page__image");
                    const url = imageUrl(img, chapterUrl);
                    if (!url) continue;
                    const rawIndex = page.getAttribute("data-index");
                    const index = rawIndex === null ? Number.NaN : Number(rawIndex);
                    const alt = img.getAttribute("alt") || "";
                    const altMatch = alt.match(/\bpage\s*(\d+)\b/i);
                    const key = Number.isFinite(index) ? index + 1 : (altMatch ? Number(altMatch[1]) : pages.size + 1);
                    pages.set(key, url);
                }
                if (reportProgress) {
                    const denominator = expectedCount > 0 ? expectedCount : pageNodes.length;
                    reportProgress(denominator > 0 ? Math.min(0.99, pages.size / denominator) : 0);
                }
            }

            iframe.addEventListener("load", async () => {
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

                const wait = (ms) => new Promise(r => setTimeout(r, ms));
                observer = new MutationObserver(() => collect(doc));
                observer.observe(doc.documentElement, {
                    childList: true,
                    subtree: true,
                    attributes: true,
                    attributeFilter: ["src", "data-src", "data-lazy-src", "class"]
                });

                // The reader pre-creates .reader-page placeholders, but only
                // inserts each image as that page approaches the viewport.
                let stableBottomPasses = 0;
                let previousHeight = -1;
                let previousLoadedCount = -1;
                let steps = 0;
                while (!finished && steps++ < 400) {
                    collect(doc);
                    if (expectedCount > 0 && pages.size >= expectedCount) break;

                    const viewport = Math.max(400, win.innerHeight || 800);
                    const height = Math.max(doc.documentElement.scrollHeight, doc.body ? doc.body.scrollHeight : 0);
                    const currentY = win.scrollY || doc.documentElement.scrollTop || 0;
                    // A larger overlap still triggers the reader's near-viewport lazy loader,
                    // while avoiding hundreds of tiny scroll steps on long chapters.
                    const nextY = Math.min(currentY + Math.floor(viewport * 1.15), Math.max(0, height - viewport));
                    win.scrollTo(0, nextY);
                    await wait(180);
                    collect(doc);

                    const atBottom = nextY >= Math.max(0, height - viewport - 8);
                    if (atBottom) {
                        await wait(500);
                        collect(doc);
                        const newHeight = Math.max(doc.documentElement.scrollHeight, doc.body ? doc.body.scrollHeight : 0);
                        if (newHeight === previousHeight && pages.size === previousLoadedCount) stableBottomPasses++;
                        else stableBottomPasses = 0;
                        previousHeight = newHeight;
                        previousLoadedCount = pages.size;
                        if (expectedCount > 0 && pages.size >= expectedCount) break;
                        if (stableBottomPasses >= 2) break;
                        // Revisit the top once in case the reader only loads
                        // images in a narrow proximity window.
                        if (stableBottomPasses === 1) win.scrollTo(0, 0);
                    }
                }

                collect(doc);
                const entries = Array.from(pages.entries()).sort((a, b) => a[0] - b[0]);
                const urls = entries.map(entry => entry[1]);
                if (!urls.length) {
                    finish(new Error("No MangaFire reader images were found"));
                } else if (expectedCount > 0 && urls.length !== expectedCount) {
                    finish(new Error("MangaFire loaded " + urls.length + " of " + expectedCount + " pages; refusing to start an incomplete download"));
                } else {
                    finish(null, urls);
                }
            });

            iframe.src = new URL(chapterUrl, window.location.href).href;
            document.body.appendChild(iframe);
        });
    }
    templateFuncs.getChapterImageUrls = function(chapterUrl, buttonGroup, reportProgress) {
        reportProgress(0);
        return getReaderImageUrls(chapterUrl, reportProgress).then((urls) => {
            reportProgress(1);
            return urls;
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
