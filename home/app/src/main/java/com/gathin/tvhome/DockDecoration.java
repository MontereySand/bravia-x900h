package com.gathin.tvhome;

import android.graphics.Rect;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

/** Keeps the pinned first row spaced from the rest without drawing a backplate. */
public class DockDecoration extends RecyclerView.ItemDecoration {
    private int dockSize;
    private final int top;
    private final int bottom;

    DockDecoration(int dockSize, float density) {
        this.dockSize = dockSize;
        top = (int) (6 * density);
        bottom = (int) (12 * density);
    }

    void setColumns(int columns) {
        dockSize = columns;
    }

    @Override
    public void getItemOffsets(@NonNull Rect outRect, @NonNull View view, @NonNull RecyclerView parent,
                               @NonNull RecyclerView.State state) {
        int pos = parent.getChildAdapterPosition(view);
        if (pos >= 0 && pos < dockSize) outRect.set(0, top, 0, bottom);
    }
}
