package com.eddyizm.tempus.homemusic;

import android.content.Context;
import android.util.AttributeSet;

import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatTextView;

/** Time label that renders Media3's clock strings in the Yandex `m:ss` / `h:mm:ss` format. */
public class YandexTimeTextView extends AppCompatTextView {
    public YandexTimeTextView(Context context) {
        super(context);
    }

    public YandexTimeTextView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public YandexTimeTextView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    public void setText(@Nullable CharSequence text, @Nullable BufferType type) {
        super.setText(PlayerTimeFormat.formatYandexTime(text), type);
    }
}
