package net.lipkau.binnacle.probe;

import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.text.TextUtils;

import java.util.TreeSet;

/** A single reading while the radio is behind Car Probe. Only the preview holds the picture. */
final class RadioSample {
    final String summary;
    final Bitmap picture;

    RadioSample(String summary, Bitmap picture) {
        this.summary = summary;
        this.picture = picture;
    }

    static RadioSample read(MediaMetadata metadata) {
        if (metadata == null) return new RadioSample("The radio session has no metadata.", null);
        StringBuilder text = new StringBuilder();
        Bitmap picture = metadata.getDescription().getIconBitmap();
        boolean link = metadata.getDescription().getIconUri() != null;
        for (String key : new TreeSet<>(metadata.keySet())) {
            // Dynavin may use its own fields outside Android's title, subtitle and icon.
            if (picture == null) picture = metadata.getBitmap(key);
            if (key.endsWith("_URI") || key.equals(MediaMetadata.METADATA_KEY_MEDIA_ID)) continue;
            CharSequence value = metadata.getText(key);
            if (TextUtils.isEmpty(value)) continue;
            text.append(key.replace("android.media.metadata.", "")).append(": ")
                    .append(Redact.text(value.toString())).append('\n');
        }
        if (text.length() == 0) text.append("No radio text.\n");
        if (picture != null) text.append("Picture: ").append(picture.getWidth()).append(" × ").append(picture.getHeight());
        else text.append(link ? "Picture link only (not opened)." : "No picture.");
        return new RadioSample(text.toString(), picture);
    }
}
