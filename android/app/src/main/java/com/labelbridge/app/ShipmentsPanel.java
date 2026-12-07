package com.labelbridge.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The Shipments tab (when turned on in Settings). Every label printed, as a shipment: who it's for, where, the tracking number, and whether
 * it's been dropped off yet. Read from the label itself on the phone (see LabelReader).
 */
final class ShipmentsPanel {
    private final Activity a;
    private View root;
    static final int ADD_PDFS = 101, EXPORT = 102;
    private static final int PAGE = 60;

    private LinearLayout list;
    private TextView summary;
    private EditText search;
    private Button showTodo, showAll;
    private boolean todoOnly;
    private int shown = PAGE;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int pollsLeft;

    ShipmentsPanel(Activity activity) {
        a = activity;
        int pad = Brand.dp(a, 16);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, Brand.dp(a, 8), pad, Brand.dp(a, 24));

        col.addView(Brand.bold(Brand.text(a, "Shipments", 24, Brand.INK)));
        summary = Brand.text(a, "", 15, Brand.INK_SOFT);
        col.addView(summary);

        search = new EditText(a);
        search.setHint("Search buyer, city, tracking or note");
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setSingleLine(true);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) { shown = PAGE; refresh(); }
        });
        col.addView(search, Brand.wide(a, 12));

        Brand.Flow filters = new Brand.Flow(a);
        showTodo = Brand.link(a, "To drop off");
        showTodo.setOnClickListener(v -> { todoOnly = true; shown = PAGE; refresh(); });
        showAll = Brand.link(a, "All");
        showAll.setOnClickListener(v -> { todoOnly = false; shown = PAGE; refresh(); });
        filters.addView(showTodo);
        filters.addView(showAll);
        LinearLayout.LayoutParams flp = Brand.wide(a, 4);
        flp.leftMargin = -Brand.dp(a, 8);
        col.addView(filters, flp);

        list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        col.addView(list);

        // Everything else, under the list.
        Brand.Flow more = new Brand.Flow(a);
        Button add = Brand.link(a, "Add labels without printing");
        add.setOnClickListener(v -> a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), ADD_PDFS));
        more.addView(add);
        Button export = Brand.link(a, "Export spreadsheet (CSV)");
        export.setOnClickListener(v -> a.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("text/csv")
                .putExtra(Intent.EXTRA_TITLE, "label-bridge-shipments.csv"), EXPORT));
        more.addView(export);
        Button allDropped = Brand.link(a, "Mark all dropped off");
        allDropped.setOnClickListener(v -> markAllDropped());
        more.addView(allDropped);
        Button deleteAll = Brand.link(a, "Delete all");
        deleteAll.setOnClickListener(v -> new android.app.AlertDialog.Builder(a, Brand.DIALOG)
                .setTitle("Delete all shipments?")
                .setMessage("The list, notes and statuses are deleted from this phone. This can't be undone.")
                .setPositiveButton("Delete all", (d, w) -> { Shipments.deleteAll(a); refresh(); })
                .setNegativeButton("Cancel", null)
                .show());
        more.addView(deleteAll);
        LinearLayout.LayoutParams mlp = Brand.wide(a, 18);
        mlp.leftMargin = -Brand.dp(a, 8);
        col.addView(more, mlp);
        col.addView(withTop(Brand.text(a, "Names, cities and tracking numbers are read from the label on this "
                + "phone and never leave it.", 13, Brand.INK_SOFT), 8));

        root = col;
        todoOnly = Shipments.toDropOff(a) > 0;
    }

    View view() { return root; }

    /** The tab was opened. */
    void show() {
        Shipments.retryUnread(a);
        pollsLeft = 20;
        refresh();
    }

    /** The tab was left (or the app paused). */
    void hide() {
        ui.removeCallbacksAndMessages(null);
    }

    private void refresh() {
        List<Shipments.Item> all = Shipments.all(a);
        int todo = 0;
        boolean reading = false;
        for (Shipments.Item i : all) {
            if (!i.droppedOff()) todo++;
            if (!i.read) reading = true;
        }
        summary.setText(all.isEmpty() ? "Every label you print shows up here."
                : todo + " to drop off · " + all.size() + " in all");
        styleFilter(showTodo, todoOnly);
        styleFilter(showAll, !todoOnly);

        String q = search.getText().toString().trim();
        List<Shipments.Item> match = new ArrayList<>();
        for (Shipments.Item i : all) {
            if (todoOnly && i.droppedOff()) continue;
            if (!q.isEmpty() && !i.matches(q)) continue;
            match.add(i);
        }
        list.removeAllViews();
        if (match.isEmpty()) {
            list.addView(withTop(Brand.text(a, all.isEmpty()
                    ? "Nothing yet. Print a label (or add one below) and it'll appear here with the buyer, "
                    + "city and tracking number."
                    : todoOnly && q.isEmpty() ? "All dropped off. Nice!" : "No shipments match.", 15, Brand.INK), 16));
        }
        for (int n = 0; n < match.size() && n < shown; n++) row(match.get(n));
        if (match.size() > shown) {
            Button more = Brand.secondary(a, "Show more (" + (match.size() - shown) + ")");
            more.setOnClickListener(v -> { shown += PAGE; refresh(); });
            list.addView(more, Brand.wide(a, 14));
        }

        // Labels are read in the background: look again shortly while any are still being read.
        ui.removeCallbacksAndMessages(null);
        if (reading && pollsLeft-- > 0) ui.postDelayed(this::refresh, 1500);
    }

    private void styleFilter(Button b, boolean on) {
        b.setTextColor(on ? Brand.ORANGE_TEXT : Brand.INK_SOFT);
        b.setPaintFlags(on ? b.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG
                : b.getPaintFlags() & ~android.graphics.Paint.UNDERLINE_TEXT_FLAG);
    }

    private void row(Shipments.Item s) {
        LinearLayout card = Brand.card(a, list);
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = Brand.bold(Brand.text(a, !s.read && s.buyer.isEmpty() ? "Reading label…" : s.title(), 17, Brand.INK));
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView pill = Brand.bold(Brand.text(a, "", 13, Brand.INK_SOFT));
        pill.setPadding(Brand.dp(a, 10), Brand.dp(a, 3), Brand.dp(a, 10), Brand.dp(a, 3));
        Brand.setPill(pill, s.droppedOff(), "Dropped off", "To drop off");
        head.addView(pill);
        card.addView(head);

        StringBuilder line = new StringBuilder();
        if (!s.market.isEmpty()) line.append(s.market).append(" · ");
        line.append(s.count == 0 ? "Added " : "Printed ").append(History.when(a, s.printed));
        if (s.count > 1) line.append(" · ").append(s.count).append("×");
        card.addView(withTop(Brand.text(a, line, 14, Brand.INK_SOFT), 4));
        if (!s.place.isEmpty() || !s.handle.isEmpty()) {
            String where = s.place + (!s.place.isEmpty() && !s.handle.isEmpty() && !s.title().equals(s.handle)
                    ? " · " + s.handle : s.place.isEmpty() ? s.handle : "");
            card.addView(withTop(Brand.text(a, where, 14, Brand.INK_SOFT), 2));
        }
        if (!s.tracking.isEmpty())
            card.addView(withTop(Brand.text(a, (s.carrier.isEmpty() ? "" : s.carrier + " ") + s.trackingSpaced(),
                    14, Brand.INK), 2));
        if (!s.note.isEmpty()) {
            TextView note = Brand.text(a, "“" + s.note + "”", 14, Brand.INK);
            note.setTypeface(note.getTypeface(), android.graphics.Typeface.ITALIC);
            card.addView(withTop(note, 4));
        }

        Brand.Flow actions = Brand.links(a, card);
        Button drop = Brand.link(a, s.droppedOff() ? "Undo" : "Dropped off ✓");
        drop.setOnClickListener(v -> {
            Shipments.update(a, s.id, i -> i.dropped = i.droppedOff() ? 0 : System.currentTimeMillis());
            refresh();
        });
        actions.addView(drop);
        if (s.trackUrl() != null) {
            Button track = Brand.link(a, "Track");
            track.setOnClickListener(v -> Web.open(a, s.trackUrl()));
            actions.addView(track);
        }
        Button more = Brand.link(a, "More");
        more.setOnClickListener(v -> details(s));
        actions.addView(more);
        card.setOnClickListener(v -> details(s));
    }

    private void details(Shipments.Item s) {
        List<String> labels = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        labels.add(s.note.isEmpty() ? "Add a note (what's in it)" : "Edit note");
        acts.add(() -> editNote(s));
        if (!s.tracking.isEmpty()) {
            labels.add("Copy tracking number");
            acts.add(() -> copy("Tracking number", s.tracking));
        }
        if (!s.order.isEmpty()) {
            labels.add("Copy order ID");
            acts.add(() -> copy("Order ID", s.order));
        }
        History.Entry h = History.find(a, s.id);
        if (h != null) {
            labels.add("Print it again");
            acts.add(() -> reprint(h));
        }
        labels.add("Delete this shipment");
        acts.add(() -> new android.app.AlertDialog.Builder(a, Brand.DIALOG)
                .setTitle("Delete this shipment?")
                .setMessage("It's removed from the list. The label itself isn't affected.")
                .setPositiveButton("Delete", (d, w) -> { Shipments.delete(a, s.id); refresh(); })
                .setNegativeButton("Cancel", null)
                .show());

        StringBuilder msg = new StringBuilder();
        if (!s.order.isEmpty()) msg.append("Order ").append(s.order).append('\n');
        if (!s.file.isEmpty()) msg.append(s.file);
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(a, Brand.DIALOG)
                .setTitle(s.title())
                .setItems(labels.toArray(new String[0]), (d, w) -> acts.get(w).run())
                .setNegativeButton("Close", null);
        if (msg.length() > 0) b.setCustomTitle(titleWith(s.title(), msg.toString().trim()));
        b.show();
    }

    private View titleWith(String title, String sub) {
        LinearLayout t = new LinearLayout(a);
        t.setOrientation(LinearLayout.VERTICAL);
        int p = Brand.dp(a, 24);
        t.setPadding(p, p, p, Brand.dp(a, 4));
        t.addView(Brand.bold(Brand.text(a, title, 20, Brand.INK)));
        TextView s = Brand.text(a, sub, 13, Brand.INK_SOFT);
        s.setTextIsSelectable(true);
        t.addView(withTop(s, 4));
        return t;
    }

    private void editNote(Shipments.Item s) {
        EditText in = new EditText(a);
        in.setHint("e.g. blue denim jacket");
        in.setText(s.note);
        in.setSelection(in.length());
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        LinearLayout box = new LinearLayout(a);
        int p = Brand.dp(a, 20);
        box.setPadding(p, Brand.dp(a, 8), p, 0);
        box.addView(in, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        new android.app.AlertDialog.Builder(a, Brand.DIALOG)
                .setTitle("Note for " + s.title())
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    String note = in.getText().toString().trim();
                    Shipments.update(a, s.id, i -> i.note = note.length() > 200 ? note.substring(0, 200) : note);
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void copy(String what, String value) {
        ClipboardManager cm = (ClipboardManager) a.getSystemService(Activity.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(what, value));
        if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(a, what + " copied", Toast.LENGTH_SHORT).show();
    }

    private void reprint(History.Entry e) {
        Prefs p = new Prefs(a);
        String route = p.ready(e.route) ? e.route : p.btReady() ? Prefs.BLUETOOTH : p.pcReady() ? Prefs.PC : null;
        if (route == null) {
            Toast.makeText(a, "Set up a printer first.", Toast.LENGTH_LONG).show();
            return;
        }
        a.startActivity(new Intent(a, ShareActivity.class)
                .putExtra(ShareActivity.EXTRA_ROUTE, route)
                .putExtra(ShareActivity.EXTRA_REPRINT, e.id));
    }

    private void markAllDropped() {
        long now = System.currentTimeMillis();
        for (Shipments.Item i : Shipments.all(a))
            if (!i.droppedOff()) Shipments.update(a, i.id, x -> x.dropped = now);
        refresh();
    }

    /** Results of the file pickers this panel opened; true if it was one of ours. */
    boolean onActivityResult(int req, int res, Intent data) {
        if (req != ADD_PDFS && req != EXPORT) return false;
        if (res != Activity.RESULT_OK || data == null) return true;
        if (req == EXPORT && data.getData() != null) {
            try (OutputStream out = a.getContentResolver().openOutputStream(data.getData())) {
                if (out == null) throw new java.io.IOException("no file");
                out.write(Shipments.csv(a).getBytes(StandardCharsets.UTF_8));
                Toast.makeText(a, "Spreadsheet saved.", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(a, "Couldn't save it: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
            return true;
        }
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return true;
        android.content.Context app = a.getApplicationContext();
        new Thread(() -> {
            PrintClient client = new PrintClient(app);
            for (Uri u : uris) {
                try {
                    byte[] pdf = client.readAll(u);
                    String name = client.displayName(u);
                    History.add(app, pdf, name, "", false);
                    Shipments.record(app, pdf, name, "", false);  // not printed: no "already printed" warning later
                } catch (Exception ignored) { }
            }
            ui.post(() -> { pollsLeft = 20; refresh(); });
        }, "add-labels").start();
        return true;
    }

    private static TextView withTop(TextView t, int dpTop) {
        t.setPadding(0, Math.round(dpTop * t.getResources().getDisplayMetrics().density), 0, 0);
        return t;
    }
}
