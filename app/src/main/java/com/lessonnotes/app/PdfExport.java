package com.lessonnotes.app;

import android.app.Activity;
import android.content.Context;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/** Exports notes through Android's print screen, where "Save as PDF" is one of the printers. */
final class PdfExport {
    private static WebView pending; // kept alive until the page has loaded

    private PdfExport() {}

    static void print(Activity a, String title, String meta, String markdown) {
        String html = "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><style>"
                + "body{font-family:Roboto,Helvetica,Arial,sans-serif;color:#1F2A2E;font-size:12pt;line-height:1.5;margin:0 6mm}"
                + "h1{font-size:21pt;margin:0 0 2pt}.meta{color:#5E6A6E;font-size:10pt;margin-bottom:14pt}"
                + "h2{font-size:15pt;margin:16pt 0 6pt}h3{font-size:13pt;margin:12pt 0 4pt}h4{font-size:12pt;margin:10pt 0 4pt}"
                + "mark{background:#FBE28F}ul{padding-left:16pt;margin:4pt 0}li{margin:2pt 0}p{margin:4pt 0}"
                + "blockquote{margin:6pt 0;padding-left:10pt;border-left:3px solid #E2D9C8;font-style:italic}"
                + "</style></head><body><h1>" + Markdown.escape(title) + "</h1><div class=\"meta\">" + Markdown.escape(meta) + "</div>"
                + Markdown.toHtml(markdown) + "</body></html>";

        WebView w = new WebView(a);
        pending = w;
        w.setWebViewClient(new WebViewClient() {
            private boolean done;

            @Override
            public void onPageFinished(WebView view, String url) {
                if (done) return;
                done = true;
                PrintManager pm = (PrintManager) a.getSystemService(Context.PRINT_SERVICE);
                String job = title.replaceAll("[\\\\/:*?\"<>|]", " ").trim();
                pm.print(job.isEmpty() ? "Lesson notes" : job, view.createPrintDocumentAdapter(job), new PrintAttributes.Builder().build());
                pending = null;
            }
        });
        w.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
    }
}
