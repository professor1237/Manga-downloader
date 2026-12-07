function mangakissF() {
    let host = window.location.host.toLowerCase().replace(/^www\./, "");

    // Chapter list container. Falls back to the generic Madara layout when a
    // site renders the list without the usual wrapper div.
    function chapterWrap() {
        let wrap = document.querySelector("div.listing-chapters_wrap");
        if (wrap) return wrap;
        let list = document.querySelector("ul.version-chap");
        if (list && list.querySelector("li.wp-manga-chapter")) return list.parentElement;
        return null;
    }

    let templateFuncs = {};

    templateFuncs.isChapterListPage = function() {
        return chapterWrap() !== null;
    };

    templateFuncs.waitChaptersLoaded = function() {
        return new Promise((resolve, reject) => {
            let loops = 0;
            let loopCalled = false;

            switch (host) {
                case "mangakiss.org":
                case "manhuaus.com":
                    if(chapterWrap() !== null){
                        loops = 0;
                        doLoop();
                    } else {
                        resolve(false);
                    }
                    break;
                case "manhuaplus.com":
                case "toonily.com":
                case "toongod.org":
                case "www.toongod.org":
                    if(chapterWrap() !== null){
                        loops = 0;
                        doLoop();
                    }
                    else{
                        loops = 0;
                        wait();
                    }
                    break;
                default:
                    start();
                    break;
            }

            function wait(){
                if(chapterWrap() !== null){
                    loops = 0;
                    doLoop();
                }else{
                    if(loops < 60){
                        loops++;
                        setTimeout(wait,1000);
                    } else {
                        resolve(false);
                    }
                }
            }
            function doLoop(){
                if (document.readyState == "complete") {
                    if(!loopCalled){
                        loopCalled = true;
                        loops = 0;
                        loop();
                    }
                }
                else{
                    window.addEventListener('load', function () {
                        if(!loopCalled){
                            loopCalled = true;
                            loops = 0;
                            loop();
                        }
                    });
                }
            }
            // loop for 60s for the chapters to show
            function loop() {
                if(document.querySelector("div.listing-chapters_wrap > i.fa-spinner")){
                    if(loops < 60){
                        loops++;
                        setTimeout(loop,1000);
                    } else {
                        resolve(false);
                    }
                }
                else{
                    start();
                }
            }

            function start(){
                // check if viewing chapters list page
                resolve(chapterWrap() !== null);
            }
        });
    };

    templateFuncs.getChapterElems = function(addRowsCallback) {
        const chapterList = chapterWrap();
        if (!chapterList) return [];

        // These sites can append chapter rows after the initial page load.
        const observer = new MutationObserver((records) => {
            let changed = false;
            for (const record of records) {
                for (const node of record.addedNodes) {
                    if (node.nodeType === Node.ELEMENT_NODE &&
                        (node.matches("li.wp-manga-chapter") ||
                         node.querySelector("li.wp-manga-chapter"))) changed = true;
                }
                for (const node of record.removedNodes) {
                    if (node.nodeType === Node.ELEMENT_NODE &&
                        (node.matches("li.wp-manga-chapter") ||
                         node.querySelector("li.wp-manga-chapter"))) changed = true;
                }
            }
            if (changed) addRowsCallback(chapterList.querySelectorAll("li.wp-manga-chapter"), true);
        });
        observer.observe(chapterList, { childList: true, subtree: true });
        return chapterList.querySelectorAll("li.wp-manga-chapter");
    };

    templateFuncs.insertNote = function(note) {
        let chapterDiv = chapterWrap();
        chapterDiv.insertBefore(note,chapterDiv.firstChild);
    };

    templateFuncs.processChapterElem = function(elem, pdfButton, zipButton) {
        let link = elem.querySelector("a").href;
        let title = elem.querySelector("a").textContent.trim();

        elem.insertBefore(zipButton,elem.firstChild);
        elem.insertBefore(pdfButton,elem.firstChild);

        return [link, title];
    };

    templateFuncs.getChapterImageUrls = function(chapterUrl, buttonGroup, reportProgress) {
        return fetchText(chapterUrl, window.location.href).then((text) => {
            // convert text to html DOM
            let parser = new DOMParser();
            let doc = parser.parseFromString(text, "text/html");
            let imgs = doc.querySelectorAll("div.page-break > img.wp-manga-chapter-img");
            if(host === "manhuaplus.com"){
                imgs = doc.querySelectorAll("div.reading-content p > img");
            }
            if(host === "toongod.org" || host === "www.toongod.org"){
                imgs = doc.querySelectorAll("div.reading-content img.wp-manga-chapter-img");
                if(imgs.length === 0){
                    imgs = doc.querySelectorAll("img.wp-manga-chapter-img");
                }
            }

            if (imgs.length === 0) {
                imgs = doc.querySelectorAll("img.wp-manga-chapter-img, div.reading-content img");
            }

            let chapImgs = [];
            for(let img of imgs){
                let src = img.dataset.src !== undefined ? img.dataset.src : img.dataset.lazySrc;
                src = src === undefined ? img.src : src.trim();
                chapImgs.push(src);
            }

            return chapImgs;
        });
    };

    templateF(templateFuncs);
}
