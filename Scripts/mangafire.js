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

    let pageListUrlCache = {};

    function getImageListUrl(chapterUrl) {
        return new Promise((resolve, reject) => {
            if (chapterUrl in pageListUrlCache) {
                resolve(pageListUrlCache[chapterUrl]);
                return;
            }

            let iframe;
            let tid = setTimeout(() => {
                if (iframe && iframe.parentNode) iframe.parentNode.removeChild(iframe);
                window.removeEventListener("message", handleMessage);
                reject("Timeout determining image list URL");
            }, 30000);

            let iframeUrl = new URL(chapterUrl, window.location.href);
            iframeUrl.hash = "#7d093b4b-ad4c-4790-b0bf-3063fd4c8f67:" + window.location.origin;
            iframe = document.createElement("iframe");
            iframe.src = iframeUrl.href;
            iframe.style.display = "none";

            function handleMessage(event) {
                if (event.origin !== iframeUrl.origin || event.source !== iframe.contentWindow ||
                    !event.data || event.data.ident !== "7d093b4b-ad4c-4790-b0bf-3063fd4c8f67") return;
                if (event.data.cmd === "done") {
                    clearTimeout(tid);
                    if (iframe.parentNode) iframe.parentNode.removeChild(iframe);
                    window.removeEventListener("message", handleMessage);
                    pageListUrlCache[chapterUrl] = event.data.result;
                    resolve(event.data.result);
                }
            }
            window.addEventListener("message", handleMessage);
            document.body.appendChild(iframe);
        });
    }

    templateFuncs.getChapterImageUrls = function(chapterUrl, buttonGroup, reportProgress) {
        reportProgress(0);
        return getImageListUrl(chapterUrl).then((url) => {
            reportProgress(0.5);
            return fetchText(url, chapterUrl).then((text) => {
                const parsed = JSON.parse(text);
                return parsed.data.pages.map(page => page.url);
            });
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
