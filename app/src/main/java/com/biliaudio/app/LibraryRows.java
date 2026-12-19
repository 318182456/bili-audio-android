package com.biliaudio.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

final class LibraryRows extends ListView {
    private final AudioUi.Palette palette;
    private final Rows rows = new Rows();
    private List<BookSections.Section> books = Collections.emptyList();
    private BookSections.Section book;
    private final Consumer<AudioLibrary.Part> play;
    private final Consumer<AudioLibrary.Part> pause;
    private final Consumer<AudioLibrary.Part> toggleExpansion;
    private final List<BookSections.Entry> visibleEntries = new ArrayList<>();
    private boolean selecting;
    private boolean files;
    private BookSections.Entry currentEpisode;
    private Set<AudioLibrary.Part> selected = Collections.emptySet();

    LibraryRows(Context context, AudioUi.Palette palette, Consumer<BookSections.Section> openBook,
                     Consumer<BookSections.Entry> openFile, Consumer<AudioLibrary.Part> play,
                     Consumer<AudioLibrary.Part> pause, Consumer<AudioLibrary.Part> toggleExpansion) {
        super(context);
        this.palette = palette;
        this.play = play;
        this.pause = pause;
        this.toggleExpansion = toggleExpansion;
        setPadding(dp(20), 0, dp(20), dp(12));
        setClipToPadding(false);
        setDivider(new ColorDrawable(palette.outline()));
        setDividerHeight(dp(1));
        setAdapter(rows);
        setOnItemClickListener((parent, view, position, id) -> {
            if (book == null && openBook != null) {
                openBook.accept(books.get(position));
            } else if (book != null) {
                openFile.accept(visibleEntries.get(position));
            }
        });
    }

    void showBooks(List<BookSections.Section> value, boolean resetScroll) {
        if (book != null || !books.equals(value)) {
            book = null;
            visibleEntries.clear();
            books = value;
            rows.notifyDataSetChanged();
        }
        if (resetScroll) {
            setSelection(0);
        }
    }

    void showFiles(BookSections.Section value, boolean selecting, Set<AudioLibrary.Part> selected,
                   boolean resetScroll) {
        showEntries(value, selecting, selected, value.lastFile(), true, resetScroll);
    }

    void showEpisodes(BookSections.Section value, BookSections.Entry currentEpisode, boolean resetScroll) {
        showEntries(value, false, Collections.emptySet(), currentEpisode, false, resetScroll);
    }

    private void showEntries(BookSections.Section value, boolean selecting, Set<AudioLibrary.Part> selected,
                             BookSections.Entry currentEpisode, boolean files, boolean resetScroll) {
        if (!Objects.equals(book, value) || this.files != files || this.selecting != selecting || !this.selected.equals(selected)
                || !Objects.equals(this.currentEpisode, currentEpisode)) {
            book = value;
            visibleEntries.clear();
            if (value != null) {
                for (BookSections.Entry entry : value.entries()) {
                    visibleEntries.add(entry);
                    if (files && !selecting) visibleEntries.addAll(entry.children());
                }
            }
            this.files = files;
            this.selecting = selecting;
            this.currentEpisode = currentEpisode;
            this.selected = new HashSet<>(selected);
            rows.notifyDataSetChanged();
        }
        if (resetScroll) {
            setSelection(0);
        }
    }

    void refreshFileStatuses() {
        if (book == null || !files) {
            return;
        }
        for (int i = 0; i < getChildCount(); i++) {
            if (getChildAt(i) instanceof FileRow row) {
                row.updateStatus();
            }
        }
    }

    private int dp(int value) {
        return AudioUi.dp(getContext(), value);
    }

    private TextView text(int size, int color) {
        TextView view = new TextView(getContext());
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return book == null ? books.size() : visibleEntries.size(); }
        @Override public Object getItem(int position) {
            return book == null ? books.get(position) : visibleEntries.get(position);
        }
        @Override public long getItemId(int position) { return position; }
        @Override public int getViewTypeCount() { return 3; }
        @Override public int getItemViewType(int position) {
            if (book == null) return 0;
            return files && visibleEntries.get(position).segment() != BookSections.Entry.FILE ? 2 : 1;
        }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            if (book == null) {
                BookRow row = recycled instanceof BookRow old ? old : new BookRow();
                row.bind(books.get(position));
                return row;
            }
            if (getItemViewType(position) == 2) {
                EpisodeRow row = recycled instanceof EpisodeRow old ? old : new EpisodeRow();
                row.bind(visibleEntries.get(position));
                return row;
            }
            FileRow row = recycled instanceof FileRow old ? old : new FileRow();
            row.bind(visibleEntries.get(position));
            return row;
        }
    }

    private final class BookRow extends LinearLayout {
        private final ImageView cover = new ImageView(getContext());
        private final TextView title = text(17, palette.paper());
        private final TextView metadata = text(13, palette.muted());
        private String artwork;

        BookRow() {
            super(LibraryRows.this.getContext());
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(80));
            setPadding(0, dp(12), 0, dp(12));
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackground(AudioUi.card(getContext(), palette.artwork(), 8));
            cover.setClipToOutline(true);
            addView(cover, new LayoutParams(dp(54), dp(54)));
            LinearLayout labels = new LinearLayout(getContext());
            labels.setOrientation(VERTICAL);
            labels.setPadding(dp(14), 0, dp(12), 0);
            title.setTypeface(null, Typeface.BOLD);
            title.setMaxLines(3);
            title.setEllipsize(TextUtils.TruncateAt.END);
            labels.addView(title);
            metadata.setPadding(0, dp(4), 0, 0);
            labels.addView(metadata);
            addView(labels, new LayoutParams(0, -2, 1));
            ImageView arrow = new ImageView(getContext());
            arrow.setImageDrawable(AudioUi.icon(AudioUi.Icon.CHEVRON_RIGHT, palette.muted()));
            arrow.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(arrow, new LayoutParams(dp(20), dp(20)));
        }

        void bind(BookSections.Section section) {
            title.setText(section.displayName());
            metadata.setText(section.summary());
            String image = section.book().cover();
            if (!Objects.equals(artwork, image) || cover.getDrawable() == null) {
                artwork = image;
                cover.setTag(null);
                cover.setPadding(dp(10), dp(10), dp(10), dp(10));
                cover.setImageDrawable(AudioUi.icon(AudioUi.Icon.HEADPHONES, palette.accent()));
                CoverImages.load(cover, image);
            }
        }
    }

    private final class EpisodeRow extends LinearLayout {
        private final TextView title = text(14, palette.paper());
        private final TextView duration = text(12, palette.muted());

        EpisodeRow() {
            super(LibraryRows.this.getContext());
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(48));
            setPadding(dp(24), dp(8), dp(6), dp(8));
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            addView(title, new LayoutParams(0, -2, 1));
            duration.setPadding(dp(10), 0, 0, 0);
            addView(duration, new LayoutParams(-2, -2));
        }

        void bind(BookSections.Entry entry) {
            PlaybackService.LastPlayed last = book.bookmark();
            boolean current = last != null && entry.contains(last.cid(), last.position());
            title.setText(entry.segment() < 0 ? entry.detail().substring(0, entry.detail().lastIndexOf(" · "))
                    : entry.name());
            title.setTextColor(current ? palette.accent() : palette.paper());
            duration.setText(AudioLibrary.time(entry.end() - entry.start()));
            setBackgroundColor(current ? palette.selected() : android.graphics.Color.TRANSPARENT);
        }
    }

    private final class FileRow extends LinearLayout {
        private final CheckBox check = new CheckBox(getContext());
        private final TextView title = text(15, palette.paper());
        private final TextView status = text(12, palette.muted());
        private final TextView size = text(12, palette.muted());

        private final android.widget.ImageButton action = new android.widget.ImageButton(getContext());
        private final android.widget.ImageButton expand = new android.widget.ImageButton(getContext());
        private boolean pausing;

        FileRow() {
            super(LibraryRows.this.getContext());
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(60));
            setPadding(0, dp(8), 0, dp(8));
            check.setClickable(false);
            check.setFocusable(false);
            check.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            check.setButtonTintList(ColorStateList.valueOf(palette.accent()));
            addView(check, new LayoutParams(dp(36), -2));
            LinearLayout labels = new LinearLayout(getContext());
            labels.setOrientation(VERTICAL);
            title.setTypeface(null, Typeface.BOLD);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            labels.addView(title);
            status.setPadding(0, dp(3), 0, 0);
            labels.addView(status);
            addView(labels, new LayoutParams(0, -2, 1));
            size.setGravity(Gravity.END);
            size.setPadding(dp(12), 0, 0, 0);
            addView(size, new LayoutParams(-2, -2));
            action.setFocusable(false);
            action.setBackground(AudioUi.clickable(getContext(), palette.subtle(), 16));
            action.setPadding(dp(12), dp(12), dp(12), dp(12));
            action.setScaleType(ImageView.ScaleType.FIT_CENTER);
            action.setOnClickListener(view -> (pausing ? pause : play).accept(entry.part()));
            LayoutParams slot = new LayoutParams(dp(48), dp(48));
            slot.setMarginStart(dp(6));
            addView(action, slot);
            expand.setFocusable(false);
            expand.setBackground(AudioUi.clickable(getContext(), android.graphics.Color.TRANSPARENT, 16));
            expand.setImageDrawable(AudioUi.icon(AudioUi.Icon.CHEVRON_RIGHT, palette.muted()));
            expand.setPadding(dp(13), dp(13), dp(13), dp(13));
            expand.setScaleType(ImageView.ScaleType.FIT_CENTER);
            expand.setOnClickListener(view -> toggleExpansion.accept(entry.part()));
            addView(expand, new LayoutParams(dp(48), dp(48)));
        }

        private BookSections.Entry entry;
        private String originalStatus;
        private boolean current;

        void bind(BookSections.Entry entry) {
            this.entry = entry;
            boolean expandable = files && !selecting && entry.audioReady() && !TransferService.isDeleting(entry.part());
            expand.setVisibility(expandable ? VISIBLE : GONE);
            if (expandable) {
                boolean open = !entry.children().isEmpty();
                expand.setRotation(open ? -90 : 90);
                expand.setContentDescription((open ? "收起" : "展开") + " P" + entry.part().page() + " 分集");
            }
            boolean checked = selecting && selected.contains(entry.part());
            check.setVisibility(selecting ? VISIBLE : GONE);
            check.setChecked(checked);
            int boundary = entry.detail().lastIndexOf(" · ");
            title.setText(entry.name());
            current = entry.equals(currentEpisode);
            setBackgroundColor(current ? palette.selected() : android.graphics.Color.TRANSPARENT);
            title.setTextColor(checked || current ? palette.accent() : palette.paper());
            originalStatus = boundary < 0 ? entry.detail() : entry.detail().substring(0, boundary);
            updateStatus();
            size.setText(boundary < 0 ? "" : entry.detail().substring(boundary + 3));
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                setStateDescription(selecting ? checked ? "已选" : "未选" : null);
            }
        }

        void updateStatus() {
            if (entry == null) {
                return;
            }
            TransferService.Status job = files ? TransferService.status(entry.part()) : null;
            boolean running = job != null && job.running();
            boolean visible = !selecting && !TransferService.isDeleting(entry.part())
                    && (files ? running : entry.segment() < 0);
            if (visible && (action.getVisibility() != VISIBLE || pausing != running || action.getDrawable() == null)) {
                pausing = running;
                action.setImageDrawable(AudioUi.icon(running ? AudioUi.Icon.PAUSE : AudioUi.Icon.PLAY, palette.accent()));
            }
            action.setVisibility(visible ? VISIBLE : GONE);
            if (visible) action.setContentDescription((running ? "暂停任务 " : "播放 ") + entry.name());
            String state = running ? job.text() : originalStatus;
            String label = current ? "上次听到 · " + state : state;
            if (!TextUtils.equals(status.getText(), label)) {
                status.setText(label);
            }
        }
    }
}
