async function templateF(funcs, groupNames=null) {
    // Some supported sites build their chapter list after WebView reports
    // page-finished. Watch for the list instead of silently giving up.
    function watchForChapterList() {
        if (funcs.__mdChapterListObserver || !document.documentElement) return;
        const observer = new MutationObserver(() => {
            if (!funcs.isChapterListPage()) return;
            observer.disconnect();
            funcs.__mdChapterListObserver = null;
            templateF(funcs, groupNames);
        });
        funcs.__mdChapterListObserver = observer;
        observer.observe(document.documentElement, { childList: true, subtree: true });
        setTimeout(() => {
            if (funcs.__mdChapterListObserver === observer) {
                observer.disconnect();
                funcs.__mdChapterListObserver = null;
                console.warn("Manga Downloader: chapter list was not detected within 60 seconds");
            }
        }, 60000);
    }

    if (!funcs.isChapterListPage()) {
        watchForChapterList();
        return;
    }

    // Avoid creating duplicate controls if an adapter re-enters templateF
    // after its own DOM observer notices a chapter-list mutation.
    if (document.querySelector("button#md-batch-download-button") || funcs.__mdTemplateInitializing) return;
    funcs.__mdTemplateInitializing = true;

    try {
        await initOptions();
    } catch (error) {
        funcs.__mdTemplateInitializing = false;
        console.error("Manga Downloader: options initialization failed", error);
        return;
    }

    // Wait for sites that expand or fetch chapter rows asynchronously. A
    // timeout/rejection must not suppress every download control when the
    // chapter-list container itself is already present.
    if (typeof funcs.waitChaptersLoaded === "function") {
        try {
            const ready = await funcs.waitChaptersLoaded();
            if (!ready) console.warn("Manga Downloader: chapter loading timed out; showing available controls");
        } catch (error) {
            console.warn("Manga Downloader: chapter loading check failed; continuing", error);
        }
    }

    if (!funcs.isChapterListPage()) {
        funcs.__mdTemplateInitializing = false;
        watchForChapterList();
        return;
    }

    // this is the rows being added or pending
    let rows = [];
    let resetPending = false;
    // to store download button for easy access
    let pdfButtons = [];
    let zipButtons = [];
    let numButtonGroups = groupNames === null ? 1 : groupNames.length;

    try {
        addNote();
        addBatchDownload();
        addDownloadButtons();
        addErrorDialog();
    } catch (error) {
        console.error("Manga Downloader: could not initialize chapter download controls", error);
        document.querySelector("#md-note")?.remove();
        document.querySelector("#md-batch-holder")?.remove();
        document.querySelector("#md-floatDiv-download")?.remove();
        document.querySelector("#md-floatDiv-error")?.remove();
        watchForChapterList();
    } finally {
        funcs.__mdTemplateInitializing = false;
    }

    // add a note for users
    function addNote() {
        let note = document.createElement("span");
        note.id = "md-note";
        note.style.fontSize = "x-large";
        note.style.color = "black";
        funcs.insertNote(note);
    }

    // add download button for each chapter
    function addDownloadButtons() {
        let initRows = funcs.getChapterElems(addDownloadButtonRows);
        addDownloadButtonRows(initRows);
    }

    function addDownloadButtonRows(newRows, reset = false) {
        let pendingRows = rows.length;
        if (reset) {
            rows = [];
            pdfButtons = [];
            zipButtons = [];
            document.querySelector("select#md-float-chapter-list").replaceChildren();
        }
        rows.push(...newRows);
        if (pendingRows) {
            // loop below is already running
            if (reset) {
                resetPending = true;
            }
            return;
        }

        let oldListLength = pdfButtons.length;
        if (oldListLength || reset) {
            let waitNote = document.querySelector("span#md-batch-note");
            waitNote.textContent = "wait, getting data from more chapters";
            waitNote.style.display = "";
            let batchDownloadButton = document.querySelector("button#md-batch-download-button");
            batchDownloadButton.disabled = "true";
        }

        function loopRows(start) {
            if (resetPending) {
                start = 0;
                oldListLength = 0;
                resetPending = false;
            }
            for (let i=start; i<rows.length; i++) {
                if (i >= start+100) {
                    let waitNote = document.querySelector("span#md-batch-note");
                    waitNote.textContent = "wait, "+i+"/"+rows.length+" Chapters.";
                    setTimeout(loopRows, 0, i);
                    break;
                }
                let pdfButtonSet = [];
                let zipButtonSet = [];
                for (let i=0; i<numButtonGroups; i++) {
                    let pdfButton = document.createElement("button");
                    let zipButton = document.createElement("button");
                    pdfButton.textContent = "pdf";
                    zipButton.textContent = "zip";
                    // disable the button until fetching images links
                    pdfButton.disabled = "true";
                    zipButton.disabled = "true";

                    pdfButtonSet.push(pdfButton);
                    zipButtonSet.push(zipButton);
                }

                let res;
                if (groupNames === null) {
                    // no groups set, pass single buttons
                    res = funcs.processChapterElem(rows[i], pdfButtonSet[0], zipButtonSet[0]);
                } else {
                    // groups set, pass arrays of buttons
                    res = funcs.processChapterElem(rows[i], pdfButtonSet, zipButtonSet);
                }

                // store chapter link
                for (let i=0; i<numButtonGroups; i++) {
                    let pdfButton = pdfButtonSet[i];
                    let zipButton = zipButtonSet[i];

                    pdfButton.referrerLink = res[0]

                    pdfButton.title = res[1];
                    zipButton.title = res[1];

                    pdfButton.removeAttribute("disabled");
                    zipButton.removeAttribute("disabled");
                    pdfButton.addEventListener("click", function(){getDownloadImages(pdfButton,zipButton,1,i);});
                    zipButton.addEventListener("click", function(){getDownloadImages(pdfButton,zipButton,2,i);});
                }
                
                // storing download button for easy access
                pdfButtons.push(pdfButtonSet);
                zipButtons.push(zipButtonSet);
            }

            if (pdfButtons.length == oldListLength + rows.length) {
                rows = [];
                addChaptersToList(oldListLength);
            }
        }
        loopRows(0);
    }

    function getDownloadImages(pdfButton, zipButton, type, group) {
        if ("imgs" in pdfButton) {
            embedImages(pdfButton, zipButton, type);
        } else {
            pdfButton.disabled = "true";
            zipButton.disabled = "true";
            let progressReported = false;

            function reportProgress(doneRatio) {
                progressReported = true;
                // changing button text to visualize process
                // the first 50%
                let percentage = doneRatio * 50;
                (type == 1 ? pdfButton : zipButton).textContent = parseInt(percentage)+"%";
            }

            getButtonImages(pdfButton, zipButton, group, reportProgress).then(() => {
                embedImages(pdfButton, zipButton, type, progressReported);
            }).catch((err) => {
                console.log("Chapter image preparation failed: " + err);
                delete pdfButton.imgs;
                delete zipButton.imgs;
                zipButton.style.display = "";
                pdfButton.removeAttribute("disabled");
                zipButton.removeAttribute("disabled");
                pdfButton.textContent = "Retry PDF";
                zipButton.textContent = "Retry ZIP";
            });
        }
    }

    // lazy fetch of image URL list
    function getButtonImages(pdfButton, zipButton, group, reportProgress) {
        let url = pdfButton.referrerLink;
        return funcs.getChapterImageUrls(url, group, reportProgress).then((imgs) => {
            pdfButton.imgs = imgs;
            zipButton.imgs = imgs;
        }).catch((err) => {
            console.log("Failed to get image URLs from "+url);
            pdfButton.imgs = [];
            zipButton.imgs = [];
            pdfButton.textContent = "Not Found";
            zipButton.style.display = "none";
            pdfButton.disabled = "true";
            zipButton.disabled = "true";
            throw err;
        });
    }

    // add batch download button
    function addBatchDownload(){
        let floatDiv = document.querySelector("div#md-floatDiv-download");
        if (floatDiv) {
            floatDiv.remove();
        }

        // add the floatDiv to document body
        floatDiv = document.createElement("div");
        floatDiv.id = "md-floatDiv-download";
        floatDiv.classList.add("md-float-modal", "md-float-modal-download");
        let floatDivContent = document.createElement("div");
        floatDivContent.classList.add("md-float-modal-content", "md-float-modal-download-content");
        let floatCloseButton = document.createElement("span");
        floatCloseButton.classList.add("md-float-close");
        floatCloseButton.innerHTML = "&times;";

        floatDivContent.appendChild(floatCloseButton);
        const batchStyle = document.createElement("style");
        batchStyle.textContent = `
            #md-floatDiv-download .md-batch-range { display:flex; flex-wrap:wrap; align-items:center; gap:7px; margin:10px 0; padding:10px; border:1px solid #cbd5e1; border-radius:10px; background:#f8fafc; }
            #md-floatDiv-download .md-batch-range label { color:#1e293b; font-size:13px; font-weight:700; }
            #md-floatDiv-download .md-batch-range input { box-sizing:border-box; width:76px; min-height:38px; padding:7px 9px; border:1px solid #94a3b8; border-radius:7px; background:#fff; color:#0f172a; font-size:14px; }
            #md-floatDiv-download .md-tool-btn { min-height:38px; padding:8px 12px; border:1px solid transparent; border-radius:8px; color:#fff; font-size:13px; font-weight:700; line-height:1.2; box-shadow:0 1px 2px rgba(15,23,42,.16); cursor:pointer; }
            #md-floatDiv-download .md-tool-btn:active { transform:translateY(1px); filter:brightness(.92); }
            #md-floatDiv-download .md-tool-range { background:#2563eb; border-color:#1d4ed8; }
            #md-floatDiv-download .md-tool-all { background:#15803d; border-color:#166534; }
            #md-floatDiv-download .md-tool-clear { background:#64748b; border-color:#475569; }
            #md-floatDiv-download .md-tool-reverse { background:#7c3aed; border-color:#6d28d9; margin:0 0 7px; }
            #md-floatDiv-download #md-float-chapter-list { box-sizing:border-box; width:100%; max-width:100%; min-height:260px; padding:7px; border:2px solid #64748b; border-radius:9px; background:#fff; color:#0f172a; font-size:14px; }
            #md-floatDiv-download #md-float-chapter-list option { padding:3px 5px; }
            #md-floatDiv-download .md-download-button { border:1px solid #4338ca; border-radius:8px; padding:9px 12px; margin:3px 4px 3px 0; font-weight:700; }
            @media (prefers-color-scheme: dark) {
                #md-floatDiv-download .md-batch-range { background:#1e293b; border-color:#475569; }
                #md-floatDiv-download .md-batch-range label { color:#e2e8f0; }
                #md-floatDiv-download .md-batch-range input { background:#0f172a; border-color:#64748b; color:#f8fafc; }
                #md-floatDiv-download #md-float-chapter-list { background:#111827; color:#f8fafc; border-color:#94a3b8; }
            }
        `;
        floatDivContent.appendChild(batchStyle);
        floatDiv.appendChild(floatDivContent);
        document.body.appendChild(floatDiv);

        // to close floating div
        floatCloseButton.onclick = function() {
            floatDiv.style.display = "none";
        };

        // create the button that show the floatDiv
        let batchDownloadButton = document.createElement("button");
        batchDownloadButton.textContent = "Batch Download";
        batchDownloadButton.id = "md-batch-download-button";
        batchDownloadButton.title = "Download multiple chapters at once";
        batchDownloadButton.disabled = "true";
        
        let waitNote = document.createElement("span");
        waitNote.textContent = "wait, getting data from all chapters";
        waitNote.id = "md-batch-note";
        let holder = document.createElement("span");
        holder.id = "md-batch-holder";
        holder.appendChild(batchDownloadButton);
        holder.appendChild(waitNote);
        // append batch button after the note
        let theNote = document.querySelector("span#md-note");
        theNote.parentElement.insertBefore(holder,theNote.nextElementSibling);

        let floatDivChapterList = document.createElement("select");
        floatDivChapterList.id = "md-float-chapter-list";
        floatDivChapterList.size = 20;
        floatDivChapterList.multiple = true;

        // quick range selection: type "from" and "to" chapter numbers
        let rangeRow = document.createElement("div");
        rangeRow.className = "md-batch-range";
        function makeRangeInput(placeholder, labelText) {
            let wrap = document.createElement("label");
            wrap.textContent = labelText + " ";
            let input = document.createElement("input");
            input.type = "number";
            input.placeholder = placeholder;
            input.setAttribute("aria-label", labelText + " chapter number");
            wrap.appendChild(input);
            rangeRow.appendChild(wrap);
            return input;
        }
        let rangeFrom = makeRangeInput("e.g. 10", "From");
        let rangeTo = makeRangeInput("e.g. 20", "To");
        let rangeButton = document.createElement("button");
        rangeButton.type = "button";
        rangeButton.className = "md-tool-btn md-tool-range";
        rangeButton.textContent = "Select range";
        let allButton = document.createElement("button");
        allButton.type = "button";
        allButton.className = "md-tool-btn md-tool-all";
        allButton.textContent = "Select all";
        let clearButton = document.createElement("button");
        clearButton.type = "button";
        clearButton.className = "md-tool-btn md-tool-clear";
        clearButton.textContent = "Clear";
        function chapterNumber(text) {
            let m = text.match(/(?:chapter|ch\.?|episode|ep\.?)\s*(\d+(?:\.\d+)?)/i) ||
                text.match(/\d+(?:\.\d+)?/);
            if (m === null) {
                return NaN;
            }
            return parseFloat(m[1] !== undefined ? m[1] : m[0]);
        }
        rangeButton.addEventListener("click", function() {
            let from = parseFloat(rangeFrom.value);
            let to = parseFloat(rangeTo.value);
            if (isNaN(from) || isNaN(to)) {
                return;
            }
            let lo = Math.min(from, to);
            let hi = Math.max(from, to);
            for (let option of floatDivChapterList.options) {
                let n = chapterNumber(option.value);
                option.selected = !option.disabled && !isNaN(n) && n >= lo && n <= hi;
            }
        });
        allButton.addEventListener("click", function() {
            for (let option of floatDivChapterList.options) {
                option.selected = !option.disabled;
            }
        });
        clearButton.addEventListener("click", function() {
            for (let option of floatDivChapterList.options) {
                option.selected = false;
            }
        });
        rangeRow.appendChild(rangeButton);
        rangeRow.appendChild(allButton);
        rangeRow.appendChild(clearButton);
        floatDivContent.appendChild(rangeRow);

        // Reverse the visible chapter order without changing each option's
        // source-button index, which is required for image preparation.
        let reverseOrderButton = document.createElement("button");
        reverseOrderButton.type = "button";
        reverseOrderButton.textContent = "Reverse chapter order";
        reverseOrderButton.className = "md-tool-btn md-tool-reverse";
        let isReversed = false;
        reverseOrderButton.addEventListener("click", function() {
            Array.from(floatDivChapterList.options).reverse().forEach(option => {
                floatDivChapterList.appendChild(option);
            });
            isReversed = !isReversed;
            reverseOrderButton.textContent = isReversed ? "Restore chapter order" : "Reverse chapter order";
        });
        floatDivContent.appendChild(reverseOrderButton);

        floatDivContent.appendChild(floatDivChapterList);

        async function getBatchImages(pdfButtonBatch, zipButtonBatch, options, progressBar, group) {
            function setOptionFromButton(option, pdfButton) {
                if (pdfButton.imgs.length === 0) {
                    option.selected = false;
                    option.disabled = true;
                    option.textContent += " FAILED";
                } else {
                    option.imgs = pdfButton.imgs;
                }
            }

            let needImgs = [];
            for (let option of options) {
                if ("imgs" in option) {
                    continue;
                }

                let pdfButton = pdfButtons[option.index][group];
                if ("imgs" in pdfButton) {
                    setOptionFromButton(option, pdfButton);
                } else {
                    needImgs.push(option);
                }
            }

            if (needImgs.length > 0) {
                pdfButtonBatch.disabled = "true";
                zipButtonBatch.disabled = "true";
                progressBar.style.display = "block";
                progressBar.style.width = "0%";
                progressBar.textContent = "Preparing 0%";
                let optionCount = needImgs.length;
                let totalDone = 0;

                function optionImages(option) {
                    let optionDone = 0;

                    function reportProgress(doneRatio) {
                        let newlyDone = doneRatio - optionDone;
                        if (newlyDone != 0) {
                            optionDone = doneRatio;
                            totalDone += newlyDone;

                            let progress = (totalDone * 100 / optionCount).toFixed(2)+"%";
                            progressBar.style.width = progress;
                            progressBar.textContent = "Preparing "+progress;
                        }
                    }

                    let pdfButton = pdfButtons[option.index][group];
                    let zipButton = zipButtons[option.index][group];
                    return getButtonImages(pdfButton, zipButton, group, reportProgress).finally(() => {
                        setOptionFromButton(option, pdfButton);
                        reportProgress(1);
                    });
                }

                await runAsyncTaskQueue(optionImages, needImgs, 3);

                pdfButtonBatch.removeAttribute("disabled");
                zipButtonBatch.removeAttribute("disabled");
                progressBar.style.display = "none";
                progressBar.style.width = "0%";
                progressBar.textContent = "0%";
            }
        }

        let buttonHolder = document.createElement("span");

        for (let i=0; i<numButtonGroups; i++) {
            let pdfButtonBatch = document.createElement("button");
            pdfButtonBatch.classList.add("md-download-button");
            let zipButtonBatch = document.createElement("button");
            zipButtonBatch.classList.add("md-download-button");
            // This option downloads each selected chapter as its own PDF.
            let separatePdfButtonBatch = document.createElement("button");
            separatePdfButtonBatch.classList.add("md-download-button");
            if (groupNames === null) {
                pdfButtonBatch.textContent = "Download Selected Chapters as ONE PDF";
                zipButtonBatch.textContent = "Download Selected Chapters as ZIP files";
                separatePdfButtonBatch.textContent = "Download Selected Chapters as separate PDF files";
            } else {
                pdfButtonBatch.textContent = "Download Selected from "+groupNames[i]+" as PDF files";
                zipButtonBatch.textContent = "Download Selected from "+groupNames[i]+" as ZIP files";
                separatePdfButtonBatch.textContent = "Download Selected from "+groupNames[i]+" as separate PDF files";
            }

            buttonHolder.appendChild(pdfButtonBatch);
            buttonHolder.appendChild(zipButtonBatch);
            buttonHolder.appendChild(separatePdfButtonBatch);
            if (i+1 < numButtonGroups) {
                let br = document.createElement("br");
                buttonHolder.appendChild(br);
            }

            pdfButtonBatch.addEventListener("click", async function() {
                await getBatchImages(pdfButtonBatch, zipButtonBatch, floatDivChapterList.selectedOptions, batchProgressBar, i);
                if (floatDivChapterList.selectedOptions.length > 0) {
                    batchEmbedImages(pdfButtonBatch, zipButtonBatch, 1, floatDivChapterList, batchProgressBar);
                }
            });

            zipButtonBatch.addEventListener("click", async function() {
                await getBatchImages(pdfButtonBatch, zipButtonBatch, floatDivChapterList.selectedOptions, batchProgressBar, i);
                if (floatDivChapterList.selectedOptions.length > 0) {
                    batchEmbedImages(pdfButtonBatch, zipButtonBatch, 2, floatDivChapterList, batchProgressBar);
                }
            });

            separatePdfButtonBatch.addEventListener("click", async function() {
                await getBatchImages(separatePdfButtonBatch, separatePdfButtonBatch, floatDivChapterList.selectedOptions, batchProgressBar, i);
                if (floatDivChapterList.selectedOptions.length > 0) {
                    batchEmbedImages(separatePdfButtonBatch, separatePdfButtonBatch, 3, floatDivChapterList, batchProgressBar);
                }
            });
        }

        floatDivContent.appendChild(buttonHolder);

        let batchProgressContainer = document.createElement("div");
        batchProgressContainer.classList.add("md-progress-container");
        let batchProgressBar = document.createElement("div");
        batchProgressBar.classList.add("md-progress-bar");
        batchProgressBar.textContent = "0%";
        batchProgressBar.style.display = "none";

        batchProgressContainer.appendChild(batchProgressBar);
        floatDivContent.appendChild(batchProgressContainer);
    }

    // add chapters to list inside floatDiv
    function addChaptersToList(iStart) {
        let waitNote = document.querySelector("span#md-batch-note");
        let floatDivChapterList = document.querySelector("select#md-float-chapter-list");

        for (let i=iStart; i<pdfButtons.length; i++) {
            let option = document.createElement("option");
            let pdfButton = pdfButtons[i][0];
            option.textContent = pdfButton.title;
            option.value = pdfButton.title;
            option.ref = pdfButton.referrerLink;
            // Keep the option linked to its source button set. Batch image
            // preparation uses this index to resolve the selected chapter.
            option.index = i;
            floatDivChapterList.appendChild(option);
        }

        waitNote.textContent = "Its Ready.";
        waitNote.style.display = "none";
        
        let batchDownloadButton = document.querySelector("button#md-batch-download-button");
        if (pdfButtons.length === 0) {
            waitNote.textContent = "Waiting for chapter links...";
            waitNote.style.display = "";
            batchDownloadButton.disabled = true;
            return;
        }
        batchDownloadButton.onclick = function(){
            let floatDiv = document.querySelector("div#md-floatDiv-download");
            floatDiv.style.display = "block";
        };
        batchDownloadButton.removeAttribute("disabled");
    }

    // add permissions error dialog
    function addErrorDialog() {
        let floatDiv = document.querySelector("div#md-floatDiv-error");
        if (floatDiv) {
            floatDiv.remove();
        }

        floatDiv = document.createElement("div");
        floatDiv.id = "md-floatDiv-error";
        floatDiv.classList.add("md-float-modal", "md-float-modal-error");
        document.body.appendChild(floatDiv);

        let floatDivContent = document.createElement("div");
        floatDivContent.classList.add("md-float-modal-content", "md-float-modal-error-content");
        floatDiv.appendChild(floatDivContent);

        let floatCloseButton = document.createElement("span");
        floatCloseButton.classList.add("md-float-close");
        floatCloseButton.innerHTML = "&times;";
        floatDivContent.appendChild(floatCloseButton);

        let errorMessage = document.createElement("p");
        errorMessage.id = "md-error-message";
        floatDivContent.appendChild(errorMessage);

        let buttonHolder = document.createElement("span");
        let optionsButton = document.createElement("button");
        optionsButton.id = "md-options-button";
        optionsButton.classList.add("md-download-button", "md-error-button");
        optionsButton.textContent = "Open Options Page";
        buttonHolder.appendChild(optionsButton);
        let retryButton = document.createElement("button");
        retryButton.id = "md-retry-button";
        retryButton.classList.add("md-download-button", "md-error-button");
        retryButton.textContent = "Retry Download";
        buttonHolder.appendChild(retryButton);
        floatDivContent.appendChild(buttonHolder);
    }
}
