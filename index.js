var host = window.location.host.toLowerCase().replace(/^www\./, '');

if(document.querySelector("span#azerty") === null){
    // to make code run only once 
    var mark = document.createElement("span");
    mark.id = "azerty";
    mark.style.display = "none";
    document.body.appendChild(mark);

    // tell the browser to use HTTPS rather than HTTP.
    let upgradeInsecure = document.createElement("meta");
    upgradeInsecure.httpEquiv = "Content-Security-Policy";
    upgradeInsecure.content = "upgrade-insecure-requests";
    document.head.insertBefore(upgradeInsecure,document.head.firstElementChild);

    switch (host) {
        case "mangakiss.org":
        case "toonily.com":
        case "toongod.org":
        case "www.toongod.org":
        case "manhuaplus.com":
        case "manhuaus.com":
            mangakissF();
            break;
        case "mangakakalot.gg":
        case "manganato.gg":
            mangakakalotF();
            break;
        case "kiryuu.org":
            kiryuuF();
            break;
        case "webtoons.com":
            webtoonsF();
            break;
        case "mangatown.com":
            mangatownF();
            break;
        case "klz9.com":
            loveheavenF();
            break;
        case "fanfox.net":
            fanfoxF();
            break;
        case "weebcentral.com":
            weebcentralF();
            break;
        case "mangaball.net":
            mangaballF();
            break;
        case "mangabuddy.com":
        case "mangak.io":
            mangabuddyF();
            break;
        case "mangago.me":
            mangagoF();
            break;
        case "mangafire.to":
            mangafireF();
            break;
        default:
            let domain = host.split(".").slice(-2).join(".");
            switch (domain) {
                case "readsnk.com":
                case "readbleachmanga.com":
                case "readblackclover.com":
                case "dbsmanga.com":
                case "readonepiece.com":
                case "readhaikyuu.com":
                case "readmha.com":
                case "readjujutsukaisen.com":
                case "readchainsawman.com":
                case "demonslayermanga.com":
                case "readdrstone.com":
                case "readnaruto.com":
                case "tokyoghoulre.com":
                case "readfairytail.com":
                case "readkingdom.com":
                case "readkaguyasama.com":
                case "readsololeveling.org":
                case "readneverland.com":
                case "readvinlandsaga.com":
                case "read7deadlysins.com":
                case "readhxh.com":
                case "readkagurabachimanga.com":
                case "readichithewitch.com":
                case "bluelockread.com":
                case "readjojos.com":
                case "readsakadays.com":
                case "readtokyorevengers.net":
                case "mangabolt.com":
                    readblackcloverF();
                    break;
                case "readopm.com":
                case "readberserk.com":
                    readopmF();
                    break;
                default:
                    // this switch is for controlling which function should be called
                    // just to not call all the functions
                    console.log("Unhandled host: "+host);
                break;
            }
            break;
    }

    // Last-resort adapter for supported sites that use the common Madara
    // chapter-list markup but have drifted from their site's original selector.
    // This does not run on reader pages: an actual chapter row is required.
    function tryGenericMadaraAdapter() {
        if (document.querySelector("button#md-batch-download-button")) return true;
        const chapterRow = document.querySelector(
            "div.listing-chapters_wrap li.wp-manga-chapter, ul.version-chap li.wp-manga-chapter"
        );
        if (!chapterRow) return false;
        console.info("Manga Downloader: using generic Madara chapter-list fallback on " + host);
        mangakissF();
        return true;
    }

    if (!tryGenericMadaraAdapter() && document.documentElement) {
        const fallbackObserver = new MutationObserver(() => {
            if (tryGenericMadaraAdapter()) fallbackObserver.disconnect();
        });
        fallbackObserver.observe(document.documentElement, { childList: true, subtree: true });
        setTimeout(() => fallbackObserver.disconnect(), 60000);
    }
}
