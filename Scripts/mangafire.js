function mangafireF() {
    let templateFuncs = {};
    let isChapterList = false;

    function getChapterList() {
        const firstChapter = document.querySelector(".chapter a.chapter__num");
        return firstChapter ? firstChapter.closest(".chapter-list, .chapters-list, .chapter-list__list, .chapters") ||
            firstChapter.parentElement.parentElement : null;
    }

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
        return document.querySelectorAll(".chapter a.chapter__num");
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
        const title = (label ? label.textContent : elem.textContent).trim().replace(/\\s+/g, " ");
        elem.before(pdfButton, zipButton);
        return [link, title];
    };

    // Current MangaFire reader pages render their page images in the DOM.
    // Read those images from a same-origin hidden chapter frame instead of
    // relying on the older postMessage image-list endpoint.
    function getReaderImageUrls(chapterUrl) {
        return new Promise((resolve, reject) => {
            const iframe = document.createElement("iframe");
            iframe.style.cssText = "display:none;width:0;height:0;border:0";
            const timeout = setTimeout(() => finish(new Error("Timed out loading MangaFire chapter images")), 30000);
            let observer = null;
            let settleTimer = null;
            let lastCount = 0;

            function finish(error, urls) {
                clearTimeout(timeout);
                clearTimeout(settleTimer);
                if (observer) observer.disconnect();
                window.removeEventListener("message", onMessage);
                if (iframe.parentNode) iframe.parentNode.removeChild(iframe);
                if (error) reject(error);
                else resolve(urls);
            }

            // The chapter frame is same-origin; no cross-origin message bridge
            // is needed to inspect the reader's image elements.
            function collectWhenReady() {
                let doc;
                try { doc = iframe.contentDocument; } catch (error) { finish(error); return; }
                if (!doc || !doc.documentElement) return;
                const collect = () => {
                    const images = Array.from(doc.querySelectorAll("img.reader-page__image"));
                    const urls = images.map(img => img.currentSrc || img.src || img.getAttribute("src"))
                        .filter(Boolean)
                        .map(url => new URL(url, chapterUrl).href);
                    if (urls.length > 0) {
                        if (urls.length !== lastCount) {
                            lastCount = urls.length;
                            clearTimeout(settleTimer);
                        }
                        settleTimer = setTimeout(() => finish(null, urls), 1000);
                    }
                };
                if (!observer) {
                    observer = new MutationObserver(collect);
                    observer.observe(doc.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ["src"] });
                }
                collect();
            }

            function onMessage(event) {
                // Intentionally no-op: retained only to ensure cleanup on all exits.
            }

            iframe.addEventListener("load", collectWhenReady);
            iframe.src = new URL(chapterUrl, window.location.href).href;
            document.body.appendChild(iframe);
        });
    }

    templateFuncs.getChapterImageUrls = function(chapterUrl, buttonGroup, reportProgress) {
        reportProgress(0);
        return getReaderImageUrls(chapterUrl).then((urls) => {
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
