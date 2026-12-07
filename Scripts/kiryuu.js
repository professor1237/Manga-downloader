function kiryuuF() {
    let templateFuncs = {};

    templateFuncs.isChapterListPage = function() {
        return document.querySelector("div#chapterlist") !== null;
    };

    templateFuncs.getChapterElems = function() {
        return document.querySelectorAll("div#chapterlist > ul > li");
    };

    templateFuncs.insertNote = function(note) {
        let chapterDiv = document.querySelector("div.bixbox.epcheck");
        chapterDiv.insertBefore(note,chapterDiv.firstChild);
    };

    templateFuncs.processChapterElem = function(elem, pdfButton, zipButton) {
        let link = elem.querySelector("div.eph-num a").href;
        let title = elem.querySelector("div.eph-num span.chapternum").textContent.trim();

        let buttonHolder = elem.querySelector("div.dt");
        buttonHolder.appendChild(pdfButton);
        buttonHolder.appendChild(zipButton);

        return [link, title];
    };

    templateFuncs.getChapterImageUrls = function(chapterUrl, buttonGroup, reportProgress) {
        return fetchText(chapterUrl, window.location.href).then((text) => {
            // convert text to html DOM
            let parser = new DOMParser();
            let doc = parser.parseFromString(text, "text/html");
            let imgs = doc.querySelectorAll("div#readerarea img");

            let chapImgs = [];
            for (const img of imgs) {
                const src = img.dataset.src || img.dataset.lazySrc || img.src;
                if (src) chapImgs.push(src);
            }
            if (chapImgs.length === 0) throw "Image list not found";
            return chapImgs;
        });
    };

    templateF(templateFuncs);
}
