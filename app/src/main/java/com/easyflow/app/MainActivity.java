package com.easyflow.app;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import androidx.media3.common.C;
import androidx.media3.common.Effect;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.ChannelMixingAudioProcessor;
import androidx.media3.common.audio.ChannelMixingMatrix;
import androidx.media3.common.audio.SonicAudioProcessor;
import androidx.media3.common.audio.SpeedProvider;
import androidx.media3.effect.FrameDropEffect;
import androidx.media3.effect.Presentation;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.DefaultEncoderFactory;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.EditedMediaItemSequence;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;
import androidx.media3.transformer.VideoEncoderSettings;
import androidx.media3.ui.PlayerView;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

  // ---------- Custom ring that shows export progress ----------
  static class RingView extends View {
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private float progress = 0f;
    private boolean spinning = true;
    private float spin = 0f;
    private final float pad;

    RingView(Context c) {
      super(c);
      float d = c.getResources().getDisplayMetrics().density;
      float stroke = 14f * d;
      pad = stroke;
      track.setStyle(Paint.Style.STROKE);
      track.setStrokeWidth(stroke);
      track.setColor(Color.parseColor("#2A2A3A"));
      arc.setStyle(Paint.Style.STROKE);
      arc.setStrokeWidth(stroke);
      arc.setStrokeCap(Paint.Cap.ROUND);
      arc.setColor(Color.parseColor("#7C6CFF"));
    }

    void setProgress(float p, boolean known) {
      progress = p;
      spinning = !known;
      invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
      float s = Math.min(getWidth(), getHeight());
      box.set(pad, pad, s - pad, s - pad);
      c.drawOval(box, track);
      if (spinning) {
        spin = (spin + 8f) % 360f;
        c.drawArc(box, spin, 90f, false, arc);
        invalidate();
      } else {
        c.drawArc(box, -90f, 360f * progress, false, arc);
      }
    }
  }

  // ---------- A clip in the project ----------
  // A video clip is a piece of a source video (srcStart to srcEnd, in ms).
  // An image clip lasts srcEnd - srcStart ms.
  static class Clip {
    final Uri uri;
    final long srcStart;
    final long srcEnd;
    final boolean isImage;
    final float speed;
    final float volume;
    final float pitch;

    Clip(Uri uri, long srcStart, long srcEnd, boolean isImage,
         float speed, float volume, float pitch) {
      this.uri = uri;
      this.srcStart = srcStart;
      this.srcEnd = srcEnd;
      this.isImage = isImage;
      this.speed = speed;
      this.volume = volume;
      this.pitch = pitch;
    }

    long durationMs() {
      return srcEnd - srcStart;
    }

    Clip withRange(long s, long e) {
            return new Clip(uri, s, e, isImage, speed, volume, pitch).keepText(this);
    }

    Clip withParams(float s, float v, float p) {
        return new Clip(uri, srcStart, srcEnd, isImage, s, v, p).keepText(this);
    }

        String text = "";
    int textColor = Color.WHITE;
    float textSize = 0.07f;
    int textPos = 2;

    Clip keepText(Clip from) {
      text = from.text;
      textColor = from.textColor;
      textSize = from.textSize;
      textPos = from.textPos;
      return this;
    }
    
    MediaItem item() {
      MediaItem.Builder b = new MediaItem.Builder().setUri(uri);
      if (!isImage) {
        b.setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(srcStart)
            .setEndPositionMs(srcEnd)
            .build());
      }
      return b.build();
    }
  }

  // ---------- The music track ----------
  // trimStart/trimEnd: the piece of the song that is used (ms in the song).
  // offsetMs: where the music starts on the timeline.
  static class Music {
    final Uri uri;
    final String name;
    final long durationMs;
    final long trimStart;
    final long trimEnd;
    final long offsetMs;
    final float speed;
    final float volume;
    final float pitch;

    Music(Uri uri, String name, long durationMs, long trimStart, long trimEnd,
          long offsetMs, float speed, float volume, float pitch) {
      this.uri = uri;
      this.name = name;
      this.durationMs = durationMs;
      this.trimStart = trimStart;
      this.trimEnd = trimEnd;
      this.offsetMs = offsetMs;
      this.speed = speed;
      this.volume = volume;
      this.pitch = pitch;
    }

    // How long the music lasts on the timeline, after speed
    long tlMs() {
      return (long) ((trimEnd - trimStart) / speed);
    }

    Music withTrim(long s, long e) {
      return new Music(uri, name, durationMs, s, e, offsetMs, speed, volume, pitch);
    }

    Music withOffset(long o) {
      return new Music(uri, name, durationMs, trimStart, trimEnd, o, speed, volume, pitch);
    }

    Music withParams(float sp, float v, float p) {
      return new Music(uri, name, durationMs, trimStart, trimEnd, offsetMs, sp, v, p);
    }
  }

  // ---------- One speed for a whole clip ----------
  static class ConstantSpeed implements SpeedProvider {
    private final float speed;

    ConstantSpeed(float speed) {
      this.speed = speed;
    }

    @Override
    public float getSpeed(long timeUs) {
      return speed;
    }

    @Override
    public long getNextSpeedChangeTimeUs(long timeUs) {
      return C.TIME_UNSET;
    }
  }

  // ---------- Timeline with video thumbnails and a playhead ----------
  static class FilmstripView extends View {
    interface Listener {
      void onSelect(int index);
    }

    private final Paint bg = new Paint();
    private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint playheadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF rect = new RectF();
    private final RectF dstRect = new RectF();
    private final android.graphics.Rect srcRect = new android.graphics.Rect();
    private final Path shape = new Path();
    private final Path triangle = new Path();
    private final float d;
    private final List<Clip> data = new ArrayList<>();
    private int selected = -1;
    private int phClip = -1;
    private float phFrac = 0f;
    private Listener listener;

    private final LruCache<String, Bitmap> cache = new LruCache<>(120);
    private final Set<String> pending = new HashSet<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private MediaMetadataRetriever retriever;
    private Uri retrieverUri;

    FilmstripView(Context c) {
      super(c);
      d = c.getResources().getDisplayMetrics().density;
      bg.setColor(Color.parseColor("#141230"));
      tick.setColor(Color.parseColor("#9E9E9E"));
      tick.setStrokeWidth(1f * d);
      basePaint.setColor(Color.parseColor("#673AB7"));
      tint.setColor(Color.argb(80, 103, 58, 183));
      shade.setColor(Color.argb(130, 0, 0, 0));
      outline.setStyle(Paint.Style.STROKE);
      outline.setStrokeWidth(1.5f * d);
      outline.setColor(Color.WHITE);
      label.setColor(Color.WHITE);
      label.setTextSize(8f * d);
      label.setTypeface(Typeface.DEFAULT_BOLD);
      playheadPaint.setColor(Color.WHITE);
    }

    void setListener(Listener l) {
      listener = l;
    }

    void setData(List<Clip> clips, int sel) {
      data.clear();
      data.addAll(clips);
      selected = sel;
      requestLayout();
      invalidate();
    }

    // clipIndex -1 hides the playhead. frac is 0..1 inside that clip.
    void setPlayhead(int clipIndex, float frac) {
      float f = Math.max(0f, Math.min(1f, frac));
      if (clipIndex == phClip && Math.abs(f - phFrac) < 0.002f) return;
      phClip = clipIndex;
      phFrac = f;
      invalidate();
    }

    float playheadX() {
      if (phClip < 0 || phClip >= data.size()) return -1f;
      float left = 8f * d;
      for (int i = 0; i < phClip; i++) left += widthOf(data.get(i)) + 3f * d;
      return left + phFrac * widthOf(data.get(phClip));
    }

    private float widthOf(Clip c) {
      float sec = (c.durationMs() / c.speed) / 1000f;
      return Math.max(56f * d, sec * 40f * d);
    }

    @Override
    protected void onMeasure(int w, int h) {
      float total = 24f * d;
      for (Clip c : data) total += widthOf(c) + 3f * d;
      int minW = getResources().getDisplayMetrics().widthPixels;
      setMeasuredDimension((int) Math.max(total, minW), (int) (40f * d));
    }

    private String num(float v) {
      return v == (int) v ? String.valueOf((int) v) : String.valueOf(v);
    }

    @Override
    protected void onDraw(Canvas canvas) {
      canvas.drawRect(0, 0, getWidth(), getHeight(), bg);
      for (float tx = 8f * d; tx < getWidth(); tx += 40f * d) {
        canvas.drawLine(tx, 0, tx, 5f * d, tick);
      }
      float left = 8f * d;
      for (int i = 0; i < data.size(); i++) {
        Clip c = data.get(i);
        float w = widthOf(c);
        rect.set(left, 9f * d, left + w, getHeight() - 3f * d);

        shape.reset();
        shape.addRoundRect(rect, 4f * d, 4f * d, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(shape);
        canvas.drawRect(rect, basePaint);
        drawThumbs(canvas, c, rect);
        canvas.drawRect(rect, tint);
        canvas.drawRect(rect.left, rect.top, rect.right, rect.top + 11f * d, shade);
        String text = (i + 1) + "  "
            + String.format(java.util.Locale.US, "%.1fs", (c.durationMs() / c.speed) / 1000f);
        if (!c.isImage) text += "  " + num(c.speed) + "x  " + Math.round(c.volume * 100) + "%";
                if (!c.text.isEmpty()) text = "[T] " + text;
        canvas.drawText(text, rect.left + 4f * d, rect.top + 9f * d, label);
        canvas.restore();

        if (i == selected) canvas.drawRoundRect(rect, 4f * d, 4f * d, outline);
        left += w + 3f * d;
      }

      float px = playheadX();
      if (px >= 0) {
        canvas.drawRect(px - 1f * d, 0, px + 1f * d, getHeight(), playheadPaint);
        triangle.reset();
        triangle.moveTo(px - 5f * d, 0);
        triangle.lineTo(px + 5f * d, 0);
        triangle.lineTo(px, 7f * d);
        triangle.close();
        canvas.drawPath(triangle, playheadPaint);
      }
    }

    private void drawThumbs(Canvas canvas, Clip c, RectF r) {
      float tileW = r.height() * 16f / 9f;
      int count = Math.max(1, (int) Math.ceil(r.width() / tileW));
      float step = r.width() / count;
      for (int k = 0; k < count; k++) {
        long t = 0;
        if (!c.isImage) {
          t = c.srcStart + (long) ((k + 0.5f) / count * c.durationMs());
          t = (t / 500) * 500;
        }
        String key = c.uri + "|" + t;
        Bitmap bmp = cache.get(key);
        if (bmp == null) {
          request(c, t, key);
          continue;
        }
        dstRect.set(r.left + k * step, r.top, r.left + (k + 1) * step, r.bottom);
        float tileAspect = dstRect.width() / dstRect.height();
        float bmpAspect = (float) bmp.getWidth() / bmp.getHeight();
        int sw;
        int sh;
        if (bmpAspect > tileAspect) {
          sh = bmp.getHeight();
          sw = (int) (sh * tileAspect);
        } else {
          sw = bmp.getWidth();
          sh = (int) (sw / tileAspect);
        }
        int sx = (bmp.getWidth() - sw) / 2;
        int sy = (bmp.getHeight() - sh) / 2;
        srcRect.set(sx, sy, sx + sw, sy + sh);
        canvas.drawBitmap(bmp, srcRect, dstRect, bmpPaint);
      }
    }

    private void request(final Clip c, final long timeMs, final String key) {
      synchronized (pending) {
        if (!pending.add(key)) return;
      }
      worker.execute(() -> {
        Bitmap bmp = null;
        try {
          bmp = c.isImage ? loadImage(c.uri) : loadFrame(c.uri, timeMs);
        } catch (Exception e) {
          bmp = null;
        }
        if (bmp != null) {
          cache.put(key, bmp);
          synchronized (pending) {
            pending.remove(key);
          }
          postInvalidate();
        }
      });
    }

    private Bitmap loadFrame(Uri uri, long timeMs) throws Exception {
      if (retriever == null || !uri.equals(retrieverUri)) {
        if (retriever != null) {
          try {
            retriever.release();
          } catch (Exception e) {
            // ignore
          }
          retriever = null;
        }
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
          r.setDataSource(getContext(), uri);
        } catch (Exception e) {
          r.release();
          throw e;
        }
        retriever = r;
        retrieverUri = uri;
      }
      String ws = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
      String hs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
      String rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
      int w = ws != null ? Integer.parseInt(ws) : 160;
      int h = hs != null ? Integer.parseInt(hs) : 90;
      if ("90".equals(rot) || "270".equals(rot)) {
        int tmp = w;
        w = h;
        h = tmp;
      }
      float scale = 160f / Math.max(w, h);
      int dw = Math.max(2, (int) (w * scale));
      int dh = Math.max(2, (int) (h * scale));
      return retriever.getScaledFrameAtTime(
          timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, dw, dh);
    }

    private Bitmap loadImage(Uri uri) throws Exception {
      BitmapFactory.Options o = new BitmapFactory.Options();
      o.inJustDecodeBounds = true;
      try (InputStream in = getContext().getContentResolver().openInputStream(uri)) {
        BitmapFactory.decodeStream(in, null, o);
      }
      int s = 1;
      while (Math.max(o.outWidth, o.outHeight) / s > 320) s *= 2;
      o.inJustDecodeBounds = false;
      o.inSampleSize = s;
      try (InputStream in2 = getContext().getContentResolver().openInputStream(uri)) {
        return BitmapFactory.decodeStream(in2, null, o);
      }
    }

    @Override
    public boolean onTouchEvent(android.view.MotionEvent e) {
      if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) return true;
      if (e.getAction() == android.view.MotionEvent.ACTION_UP) {
        float left = 8f * d;
        for (int i = 0; i < data.size(); i++) {
          float w = widthOf(data.get(i));
          if (e.getX() >= left && e.getX() <= left + w) {
            if (listener != null) listener.onSelect(i);
            return true;
          }
          left += w + 3f * d;
        }
        if (listener != null) listener.onSelect(-1);
        return true;
      }
      return super.onTouchEvent(e);
    }
  }

  // ---------- Music lane under the timeline ----------
  static class MusicLaneView extends View {
    interface Listener {
      void onTap();
    }

    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bar = new RectF();
    private final float d;
    private final List<Clip> data = new ArrayList<>();
    private Music music;
    private boolean selected = false;
    private Listener listener;

    MusicLaneView(Context c) {
      super(c);
      d = c.getResources().getDisplayMetrics().density;
      setBackgroundColor(Color.parseColor("#141230"));
      barPaint.setColor(Color.parseColor("#5E548E"));
      outline.setStyle(Paint.Style.STROKE);
      outline.setStrokeWidth(1.5f * d);
      outline.setColor(Color.WHITE);
      textPaint.setColor(Color.WHITE);
      textPaint.setTextSize(8f * d);
      textPaint.setTypeface(Typeface.DEFAULT_BOLD);
    }

    void setListener(Listener l) {
      listener = l;
    }

    void setData(List<Clip> clips, Music m, boolean isSelected) {
      data.clear();
      data.addAll(clips);
      music = m;
      selected = isSelected;
      requestLayout();
      invalidate();
    }

    private float widthOf(Clip c) {
      float sec = (c.durationMs() / c.speed) / 1000f;
      return Math.max(56f * d, sec * 40f * d);
    }

    private float clipsEndX() {
      float left = 8f * d;
      for (Clip c : data) left += widthOf(c) + 3f * d;
      return left;
    }

    // Converts a timeline time (ms) to an x position, matching the clip blocks above
    private float xAt(long tlMs) {
      float left = 8f * d;
      long acc = 0;
      for (Clip c : data) {
        long dur = Math.max(1, (long) (c.durationMs() / c.speed));
        float w = widthOf(c);
        if (tlMs < acc + dur) return left + (tlMs - acc) * w / dur;
        left += w + 3f * d;
        acc += dur;
      }
      return left + (tlMs - acc) / 1000f * 40f * d;
    }

    @Override
    protected void onMeasure(int w, int h) {
      float right = clipsEndX() + 16f * d;
      if (music != null) {
        right = Math.max(right, xAt(music.offsetMs + music.tlMs()) + 16f * d);
      }
      int minW = getResources().getDisplayMetrics().widthPixels;
      int height = music == null ? 0 : (int) (20f * d);
      setMeasuredDimension((int) Math.max(right, minW), height);
    }

    private void computeBar() {
      float left = xAt(music.offsetMs);
      float right = xAt(music.offsetMs + music.tlMs());
      if (right < left + 24f * d) right = left + 24f * d;
      bar.set(left, 2f * d, right, getHeight() - 2f * d);
    }

    @Override
    protected void onDraw(Canvas canvas) {
      if (music == null) return;
      computeBar();
      canvas.drawRoundRect(bar, 4f * d, 4f * d, barPaint);
      canvas.save();
      canvas.clipRect(bar);
      String text = "Music: " + music.name + "   "
          + String.format(java.util.Locale.US, "%.1f-%.1fs", music.trimStart / 1000f,
              music.trimEnd / 1000f)
          + "   " + (music.speed == (int) music.speed ? String.valueOf((int) music.speed)
              : String.valueOf(music.speed)) + "x   "
          + Math.round(music.volume * 100) + "%";
      canvas.drawText(text, bar.left + 5f * d, bar.centerY() + 3f * d, textPaint);
      canvas.restore();
      if (selected) canvas.drawRoundRect(bar, 4f * d, 4f * d, outline);
    }

    @Override
    public boolean onTouchEvent(android.view.MotionEvent e) {
      if (music == null) return false;
      if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) return true;
      if (e.getAction() == android.view.MotionEvent.ACTION_UP) {
        computeBar();
        if (e.getX() >= bar.left && e.getX() <= bar.right && listener != null) {
          listener.onTap();
        }
        return true;
      }
      return super.onTouchEvent(e);
    }
  }

  // ---------- Options ----------
  private static final int PICK = 1;
  private static final int PICK_MUSIC = 2;
  private static final long IMAGE_MS = 3000;
  private static final String[] QUALITY_LABELS = {
      "Original size", "180p", "240p", "360p", "480p",
      "720p (HD)", "1080p (Full HD)", "1440p (2K)", "2160p (4K)", "4320p (8K)"};
  private static final int[] QUALITY_HEIGHTS = {0, 180, 240, 360, 480, 720, 1080, 1440, 2160, 4320};
  private static final String[] FPS_LABELS = {
      "Original fps", "24 fps", "30 fps", "60 fps", "120 fps", "240 fps"};
  private static final float[] FPS_VALUES = {0f, 24f, 30f, 60f, 120f, 240f};
  private static final String[] BITRATE_LABELS = {
      "Auto bitrate", "1 Mbps", "2 Mbps", "4 Mbps", "8 Mbps", "16 Mbps", "30 Mbps", "50 Mbps"};
  private static final int[] BITRATES = {
      0, 1000000, 2000000, 4000000, 8000000, 16000000, 30000000, 50000000};
  private static final String[] SPEED_LABELS = {
      "0.1x", "0.25x", "0.5x", "0.75x", "1x speed", "1.5x", "2x", "3x", "4x", "5x", "6x", "8x", "10x"};
  private static final float[] SPEED_VALUES = {
      0.1f, 0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f, 3f, 4f, 5f, 6f, 8f, 10f};
  private static final String[] VOLUME_LABELS = {
      "Muted", "25% vol", "50% vol", "100% vol", "150% vol", "200% vol"};
  private static final float[] VOLUME_VALUES = {0f, 0.25f, 0.5f, 1f, 1.5f, 2f};

  // ---------- State ----------
  private ExoPlayer player;
  private ExoPlayer musicPlayer;
  private PlayerView playerView;
  private ImageView imageView;
  private SeekBar seekBar;
  private TextView timeText, status, limits;
  private Button playBtn;
  private Spinner quality, fpsSpinner, bitrateSpinner, speedSpinner, volumeSpinner;
  private CheckBox pitchCheck;
  private Uri videoUri;       // the file shown in the preview
  private Uri loadedUri;      // the video currently loaded in the player
  private boolean previewIsImage = false;
  private boolean seeking = false;
  private boolean sequenceMode = false;                  // true while the timeline is playing
  private boolean pendingPick = false;                   // a picked video that is not added yet
  private boolean musicSelected = false;
  private final List<Integer> seqMap = new ArrayList<>(); // player item index -> clip index
  private long startMs = 0;
  private long endMs = 0;
  private long playheadTlMs = 0;
  private final List<Clip> clips = new ArrayList<>();
  private Music music;
  private int maxBitrate = 0;
  private String limitsText = "";
  private String adjustNote = "";

  private FilmstripView timeline;
  private MusicLaneView musicLane;
  private android.widget.HorizontalScrollView tlScroll;
  private TextView timelineInfo;
  private int selectedClip = -1;

  private Transformer transformer;
  private File currentOut;
  private final List<File> tempFiles = new ArrayList<>();
  private boolean exporting = false;
  private boolean overlayFinished = false;
  private long exportStart;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final ProgressHolder holder = new ProgressHolder();

  private LinearLayout overlay;
  private RingView ring;
  private TextView ovTitle, ovPercent, ovDetail, ovTime;
  private Button ovButton;

  private final Runnable poll = new Runnable() {
    @Override
    public void run() {
      if (!exporting || transformer == null) return;
      int st = transformer.getProgress(holder);
      if (st == Transformer.PROGRESS_STATE_AVAILABLE) {
        ring.setProgress(holder.progress / 100f, true);
        ovPercent.setText(holder.progress + "%");
      } else {
        ring.setProgress(0f, false);
        ovPercent.setText("...");
      }
      long s = (System.currentTimeMillis() - exportStart) / 1000;
           String eta = "";
      if (st == Transformer.PROGRESS_STATE_AVAILABLE && holder.progress >= 5) {
        eta = "   |   about " + (s * (100 - holder.progress) / holder.progress) + "s left";
      }
      ovTime.setText("Time: " + s + "s" + eta);
      handler.postDelayed(this, 300);
    }
  };

  // Keeps the seek bar, time readout and playhead up to date
  private final Runnable ticker = new Runnable() {
    @Override
    public void run() {
      if (musicSelected && music != null) {
        if (musicPlayer != null) {
          long pos = Math.max(0, musicPlayer.getCurrentPosition());
          long dur = music.durationMs;
          if (dur > 0 && !seeking) seekBar.setProgress((int) Math.min(1000, pos * 1000 / dur));
          timeText.setText("Music " + fmt(pos) + " / " + fmt(dur)
              + "   (trim " + fmt(music.trimStart) + " to " + fmt(music.trimEnd) + ")");
          playBtn.setText(musicPlayer.isPlaying() ? "Pause" : "Play");
        }
        timeline.setPlayhead(-1, 0f);
      } else if (player != null && sequenceMode) {
        long total = sequenceTotalMs();
        int idx = player.getCurrentMediaItemIndex();
        long elapsed = 0;
        for (int k = 0; k < idx && k < seqMap.size(); k++) {
          int ci = seqMap.get(k);
          if (ci < clips.size()) elapsed += clipTlMs(clips.get(ci));
        }
        if (idx >= 0 && idx < seqMap.size() && seqMap.get(idx) < clips.size()) {
          Clip cur = clips.get(seqMap.get(idx));
          long pos = Math.max(0, player.getCurrentPosition());
          elapsed += (long) (pos / cur.speed);
          timeline.setPlayhead(seqMap.get(idx),
              cur.durationMs() > 0 ? (float) pos / cur.durationMs() : 0f);
          followPlayhead();
        }
        playheadTlMs = elapsed;
        if (total > 0) {
          if (!seeking) seekBar.setProgress((int) Math.min(1000, elapsed * 1000 / total));
          timeText.setText("Timeline: " + fmt(elapsed) + " / " + fmt(total));
        }
        playBtn.setText(player.isPlaying() ? "Pause" : "Play");
      } else if (player != null && !previewIsImage) {
        long dur = player.getDuration();
        long pos = player.getCurrentPosition();
        if (dur > 0) {
          if (!seeking) seekBar.setProgress((int) (pos * 1000 / dur));
          timeText.setText(fmt(pos) + " / " + fmt(dur));
        }
        playBtn.setText(player.isPlaying() ? "Pause" : "Play");
        if (selectedClip >= 0 && selectedClip < clips.size()) {
          Clip sc = clips.get(selectedClip);
          if (!sc.isImage && sc.uri.equals(loadedUri) && sc.durationMs() > 0) {
            timeline.setPlayhead(selectedClip, (float) (pos - sc.srcStart) / sc.durationMs());
            long base = 0;
            for (int i = 0; i < selectedClip; i++) base += clipTlMs(clips.get(i));
            playheadTlMs = base + (long) (Math.max(0, pos - sc.srcStart) / sc.speed);
          } else {
            timeline.setPlayhead(-1, 0f);
          }
        } else {
          timeline.setPlayhead(-1, 0f);
        }
      } else {
        playBtn.setText("Play");
        timeline.setPlayhead(-1, 0f);
      }
      syncPreview();
      handler.postDelayed(this, 100);
    }
  };

  private String fmt(long ms) {
    return String.format(java.util.Locale.US, "%.2fs", ms / 1000.0);
  }

  @Override
  protected void onCreate(Bundle b) {
    super.onCreate(b);
    readLimits();

    FrameLayout rootFrame = new FrameLayout(this);

    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);

    Button pick = new Button(this);
    pick.setText("Pick a video or image");
    root.addView(pick, wrap());

    // Preview area: the video player, with an image view on top for pictures
    FrameLayout previewFrame = new FrameLayout(this);
    playerView = new PlayerView(this);
    playerView.setUseController(false);
    previewFrame.addView(playerView, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    imageView = new ImageView(this);
    imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
    imageView.setBackgroundColor(Color.BLACK);
    imageView.setVisibility(View.GONE);
    previewFrame.addView(imageView, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    root.addView(previewFrame, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    // Time readout and seek bar
    timeText = new TextView(this);
    timeText.setText("0.00s / 0.00s");
    timeText.setTextSize(12);
    timeText.setPadding(24, 4, 24, 0);
    timeText.setVisibility(View.GONE);
    root.addView(timeText, wrap());

    seekBar = new SeekBar(this);
    seekBar.setMax(1000);
    root.addView(seekBar, wrap());
    seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      @Override
      public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
        if (!fromUser) return;
        if (musicSelected && music != null && musicPlayer != null) {
          musicPlayer.seekTo(music.durationMs * p / 1000);
          return;
        }
        if (player == null) return;
        if (sequenceMode) {
          seekSequence(sequenceTotalMs() * p / 1000);
          return;
        }
        if (!previewIsImage) {
          long dur = player.getDuration();
          if (dur > 0) player.seekTo(dur * p / 1000);
        }
      }

      @Override
      public void onStartTrackingTouch(SeekBar s) {
        seeking = true;
      }

      @Override
      public void onStopTrackingTouch(SeekBar s) {
        seeking = false;
      }
    });

    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    Button setStart = new Button(this);
    setStart.setText("Set start");
    playBtn = new Button(this);
    playBtn.setText("Play");
    Button setEnd = new Button(this);
    setEnd.setText("Set end");
    row.addView(setStart, half());
    row.addView(playBtn, half());
    row.addView(setEnd, half());
    root.addView(row, wrap());

    status = new TextView(this);
    status.setText("Pick a video or image first");
    status.setPadding(24, 8, 24, 8);
    root.addView(status, wrap());

    // Timeline
    timelineInfo = new TextView(this);
    timelineInfo.setTextSize(12);
    timelineInfo.setPadding(24, 0, 24, 4);
    root.addView(timelineInfo, wrap());

    timeline = new FilmstripView(this);
    timeline.setListener(index -> {
      musicSelected = false;
      stopAudition();
      selectedClip = index;
      refreshTimeline();
      if (index >= 0 && index < clips.size()) showClip(clips.get(index));
    });
    musicLane = new MusicLaneView(this);
    musicLane.setListener(() -> selectMusic());
    LinearLayout tlColumn = new LinearLayout(this);
    tlColumn.setOrientation(LinearLayout.VERTICAL);
    tlColumn.addView(timeline);
    tlColumn.addView(musicLane);
    tlScroll = new android.widget.HorizontalScrollView(this);
    tlScroll.setHorizontalScrollBarEnabled(false);
    tlScroll.addView(tlColumn);
    root.addView(tlScroll, wrap());

    LinearLayout tlRow = new LinearLayout(this);
    tlRow.setOrientation(LinearLayout.HORIZONTAL);
    Button moveLeft = new Button(this);
    moveLeft.setText("Left");
    Button moveRight = new Button(this);
    moveRight.setText("Right");
    Button splitBtn = new Button(this);
    splitBtn.setText("Split");
    Button deleteClip = new Button(this);
    deleteClip.setText("Delete");
    tlRow.addView(moveLeft, half());
    tlRow.addView(moveRight, half());
    tlRow.addView(splitBtn, half());
    tlRow.addView(deleteClip, half());
    root.addView(tlRow, wrap());

    // Speed, volume and pitch: they edit the selected clip (or the music)
    android.widget.AdapterView.OnItemSelectedListener paramsListener =
        new android.widget.AdapterView.OnItemSelectedListener() {
          @Override
          public void onItemSelected(android.widget.AdapterView<?> parent, View view,
                                     int position, long id) {
            onParamsChanged();
          }

          @Override
          public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        };

    speedSpinner = makeSpinner(SPEED_LABELS);
    speedSpinner.setSelection(4); // 1x speed
    volumeSpinner = makeSpinner(VOLUME_LABELS);
    volumeSpinner.setSelection(3); // 100%
    pitchCheck = new CheckBox(this);
    pitchCheck.setText("Pitch follows speed");
    pitchCheck.setTextSize(11);
    speedSpinner.setOnItemSelectedListener(paramsListener);
    volumeSpinner.setOnItemSelectedListener(paramsListener);
    pitchCheck.setOnCheckedChangeListener((button, checked) -> onParamsChanged());

    LinearLayout rowSV = new LinearLayout(this);
    rowSV.setOrientation(LinearLayout.HORIZONTAL);
    rowSV.setGravity(Gravity.CENTER_VERTICAL);
    rowSV.addView(speedSpinner, half());
    rowSV.addView(volumeSpinner, half());
    rowSV.addView(pitchCheck, half());
    root.addView(rowSV, wrap());

    LinearLayout row2 = new LinearLayout(this);
    row2.setOrientation(LinearLayout.HORIZONTAL);
    Button addClip = new Button(this);
    addClip.setText("Add clip");
    Button clear = new Button(this);
    clear.setText("Clear all");
    row2.addView(addClip, half());
    row2.addView(clear, half());
    root.addView(row2, wrap());

    // Music
    Button addMusic = new Button(this);
    addMusic.setText("Add music");
    Button removeMusic = new Button(this);
    removeMusic.setText("Remove");
    Button placeHere = new Button(this);
    placeHere.setText("Place here");
    LinearLayout rowM = new LinearLayout(this);
    rowM.setOrientation(LinearLayout.HORIZONTAL);
    rowM.addView(addMusic, half());
    rowM.addView(removeMusic, half());
    rowM.addView(placeHere, half());
    root.addView(rowM, wrap());

    LinearLayout row3 = new LinearLayout(this);
    row3.setOrientation(LinearLayout.HORIZONTAL);
    quality = makeSpinner(QUALITY_LABELS);
    fpsSpinner = makeSpinner(FPS_LABELS);
    row3.addView(quality, half());
    row3.addView(fpsSpinner, half());
    root.addView(row3, wrap());

    bitrateSpinner = makeSpinner(BITRATE_LABELS);
    root.addView(bitrateSpinner, wrap());

    limits = new TextView(this);
    limits.setText(limitsText);
    limits.setTextSize(12);
    limits.setPadding(24, 0, 24, 8);
    root.addView(limits, wrap());

    Button export = new Button(this);
    export.setText("Export");
    root.addView(export, wrap());

        addExtraControls(root);
    
    rootFrame.addView(root, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    buildOverlay(rootFrame);
    setContentView(rootFrame);

    pick.setOnClickListener(v -> {
      Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
      i.addCategory(Intent.CATEGORY_OPENABLE);
      i.setType("*/*");
      i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"video/*", "image/*"});
      startActivityForResult(i, PICK);
    });

    addMusic.setOnClickListener(v -> {
      Intent mi = new Intent(Intent.ACTION_OPEN_DOCUMENT);
      mi.addCategory(Intent.CATEGORY_OPENABLE);
      mi.setType("audio/*");
      startActivityForResult(mi, PICK_MUSIC);
    });

    removeMusic.setOnClickListener(v -> {
      music = null;
      musicSelected = false;
      if (musicPlayer != null) {
        musicPlayer.pause();
        musicPlayer.clearMediaItems();
      }
      refreshTimeline();
      status.setText("Music removed.");
    });

    placeHere.setOnClickListener(v -> {
      if (music == null) {
        status.setText("Add music first.");
        return;
      }
      music = music.withOffset(Math.max(0, playheadTlMs));
      refreshTimeline();
      status.setText("Music now starts at " + fmt(music.offsetMs) + " on the timeline.");
    });

    playBtn.setOnClickListener(v -> onPlayPressed());

    setStart.setOnClickListener(v -> {
      if (musicSelected && music != null) {
        trimMusic(true);
        return;
      }
      if (sequenceMode) {
        status.setText("Tap a clip in the timeline to trim it.");
        return;
      }
      if (player == null || previewIsImage) return;
      startMs = player.getCurrentPosition();
      if (endMs <= startMs) endMs = player.getDuration();
      showTimes();
    });

    setEnd.setOnClickListener(v -> {
      if (musicSelected && music != null) {
        trimMusic(false);
        return;
      }
      if (sequenceMode) {
        status.setText("Tap a clip in the timeline to trim it.");
        return;
      }
      if (player == null || previewIsImage) return;
      endMs = player.getCurrentPosition();
      showTimes();
    });

    addClip.setOnClickListener(v -> addCurrentClip());

    clear.setOnClickListener(v -> {
      exitSequence();
      clips.clear();
      selectedClip = -1;
      pendingPick = false;
      refreshTimeline();
      status.setText("Cleared. Clips in project: 0");
    });

    moveLeft.setOnClickListener(v -> {
      if (selectedClip > 0) {
        exitSequence();
        java.util.Collections.swap(clips, selectedClip, selectedClip - 1);
        selectedClip--;
        refreshTimeline();
      }
    });
    moveRight.setOnClickListener(v -> {
      if (selectedClip >= 0 && selectedClip < clips.size() - 1) {
        exitSequence();
        java.util.Collections.swap(clips, selectedClip, selectedClip + 1);
        selectedClip++;
        refreshTimeline();
      }
    });
    deleteClip.setOnClickListener(v -> {
      if (selectedClip >= 0 && selectedClip < clips.size()) {
        exitSequence();
        clips.remove(selectedClip);
        selectedClip = -1;
        refreshTimeline();
      }
    });
    splitBtn.setOnClickListener(v -> splitSelected());

    export.setOnClickListener(v -> exportProject());

    refreshTimeline();
    handler.post(ticker);
  }

    // ---------- Text and saved projects ----------
  private void addExtraControls(LinearLayout root) {
    LinearLayout r = new LinearLayout(this);
    r.setOrientation(LinearLayout.HORIZONTAL);
    Button textBtn = new Button(this);
    textBtn.setText("Text");
    Button saveBtn = new Button(this);
    saveBtn.setText("Save");
    Button openBtn = new Button(this);
    openBtn.setText("Projects");
    r.addView(textBtn, half());
    r.addView(saveBtn, half());
    r.addView(openBtn, half());
    root.addView(r, wrap());
    textBtn.setOnClickListener(v -> editText());
    saveBtn.setOnClickListener(v -> askSaveName());
    openBtn.setOnClickListener(v -> showProjects());
    handler.post(this::offerResume);
  }

  private void editText() {
    if (selectedClip < 0 || selectedClip >= clips.size()) {
      status.setText("Tap a clip in the timeline first.");
      return;
    }
    final int index = selectedClip;
    final Clip old = clips.get(index);
    final float[] sizes = {0.05f, 0.07f, 0.11f};
    final int[] colors = {Color.WHITE, Color.YELLOW, Color.RED, Color.BLACK, Color.parseColor("#673AB7")};

    final android.widget.EditText input = new android.widget.EditText(this);
    input.setHint("Type your text");
    input.setSingleLine(true);
    input.setText(old.text);
    final Spinner pos = makeSpinner(new String[] {"Top", "Middle", "Bottom"});
    pos.setSelection(old.textPos);
    final Spinner size = makeSpinner(new String[] {"Small", "Medium", "Large"});
    size.setSelection(indexOf(sizes, old.textSize));
    final Spinner color = makeSpinner(new String[] {"White", "Yellow", "Red", "Black", "Purple"});
    for (int i = 0; i < colors.length; i++) {
      if (colors[i] == old.textColor) color.setSelection(i);
    }

    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(40, 20, 40, 0);
    box.addView(input, wrap());
    box.addView(pos, wrap());
    box.addView(size, wrap());
    box.addView(color, wrap());

    new android.app.AlertDialog.Builder(this)
        .setTitle("Text on clip " + (index + 1))
        .setView(box)
        .setPositiveButton("Apply", (dialog, which) -> {
          Clip n = old.withParams(old.speed, old.volume, old.pitch);
          n.text = input.getText().toString().trim();
          n.textPos = pos.getSelectedItemPosition();
          n.textSize = sizes[size.getSelectedItemPosition()];
          n.textColor = colors[color.getSelectedItemPosition()];
          clips.set(index, n);
          refreshTimeline();
          status.setText("Text updated. It shows in the export.");
        })
        .setNeutralButton("Remove text", (dialog, which) -> {
          Clip n = old.withParams(old.speed, old.volume, old.pitch);
          n.text = "";
          clips.set(index, n);
          refreshTimeline();
        })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void addTextOverlay(List<Effect> effects, Clip clip, int exportHeight) {
    if (clip.text.isEmpty()) return;
    int srcW = 1280;
    int srcH = 720;
    try {
      if (clip.isImage) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(clip.uri)) {
          BitmapFactory.decodeStream(in, null, o);
        }
        srcW = o.outWidth;
        srcH = o.outHeight;
      } else {
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        m.setDataSource(this, clip.uri);
        srcW = Integer.parseInt(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
        srcH = Integer.parseInt(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
        String rot = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
        if ("90".equals(rot) || "270".equals(rot)) {
          int t = srcW;
          srcW = srcH;
          srcH = t;
        }
        m.release();
      }
    } catch (Exception e) {
      // keep the default size
    }
    int frameH = exportHeight > 0 ? exportHeight : srcH;
    int frameW = Math.max(1, frameH * srcW / Math.max(1, srcH));

    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    p.setTypeface(Typeface.DEFAULT_BOLD);
    p.setColor(clip.textColor);
    p.setTextSize(frameH * clip.textSize);
    float max = frameW * 0.9f;
    float wide = p.measureText(clip.text);
    if (wide > max) p.setTextSize(p.getTextSize() * max / wide);
    p.setShadowLayer(p.getTextSize() * 0.12f, 0, 0,
        clip.textColor == Color.BLACK ? Color.WHITE : Color.BLACK);

    int pad = (int) (p.getTextSize() * 0.3f) + 2;
    Bitmap bmp = Bitmap.createBitmap((int) p.measureText(clip.text) + pad * 2,
        (int) (p.descent() - p.ascent()) + pad * 2, Bitmap.Config.ARGB_8888);
    new Canvas(bmp).drawText(clip.text, pad, pad - p.ascent(), p);

    float y = clip.textPos == 0 ? 0.75f : clip.textPos == 1 ? 0f : -0.75f;
    androidx.media3.effect.OverlaySettings settings =
        new androidx.media3.effect.OverlaySettings.Builder()
            .setBackgroundFrameAnchor(0f, y)
            .build();
    androidx.media3.effect.TextureOverlay layer =
        androidx.media3.effect.BitmapOverlay.createStaticBitmapOverlay(bmp, settings);
    effects.add(new androidx.media3.effect.OverlayEffect(
        com.google.common.collect.ImmutableList.of(layer)));
  }

  private File projectsDir() {
    File dir = new File(getFilesDir(), "projects");
    dir.mkdirs();
    return dir;
  }

  // Asks Android to let the app open this file again after a restart
  private void keepAccess(Uri uri) {
    try {
      getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
    } catch (Exception e) {
      // not every file source allows this
    }
  }

  private boolean saveProject(File file) {
    try {
      org.json.JSONArray list = new org.json.JSONArray();
      for (Clip c : clips) {
        keepAccess(c.uri);
        org.json.JSONObject o = new org.json.JSONObject();
        o.put("uri", c.uri.toString()).put("start", c.srcStart).put("end", c.srcEnd);
        o.put("image", c.isImage).put("speed", c.speed).put("volume", c.volume).put("pitch", c.pitch);
        o.put("text", c.text).put("color", c.textColor).put("size", c.textSize).put("pos", c.textPos);
        list.put(o);
      }
      org.json.JSONObject all = new org.json.JSONObject().put("clips", list);
      if (music != null) {
        keepAccess(music.uri);
        org.json.JSONObject m = new org.json.JSONObject();
        m.put("uri", music.uri.toString()).put("name", music.name).put("length", music.durationMs);
        m.put("start", music.trimStart).put("end", music.trimEnd).put("offset", music.offsetMs);
        m.put("speed", music.speed).put("volume", music.volume).put("pitch", music.pitch);
        all.put("music", m);
      }
      try (java.io.FileOutputStream os = new java.io.FileOutputStream(file)) {
        os.write(all.toString().getBytes("UTF-8"));
      }
      return true;
    } catch (Exception e) {
      status.setText("Could not save: " + e.getMessage());
      return false;
    }
  }

  private void loadProject(File file) {
    try {
      String json = new String(java.nio.file.Files.readAllBytes(file.toPath()), "UTF-8");
      org.json.JSONObject all = new org.json.JSONObject(json);
      org.json.JSONArray list = all.getJSONArray("clips");
      List<Clip> loaded = new ArrayList<>();
      for (int i = 0; i < list.length(); i++) {
        org.json.JSONObject o = list.getJSONObject(i);
        Clip c = new Clip(Uri.parse(o.getString("uri")), o.getLong("start"), o.getLong("end"),
            o.getBoolean("image"), (float) o.getDouble("speed"),
            (float) o.getDouble("volume"), (float) o.getDouble("pitch"));
        c.text = o.optString("text", "");
        c.textColor = o.optInt("color", Color.WHITE);
        c.textSize = (float) o.optDouble("size", 0.07);
        c.textPos = o.optInt("pos", 2);
        loaded.add(c);
      }
      Music newMusic = null;
      org.json.JSONObject m = all.optJSONObject("music");
      if (m != null) {
        newMusic = new Music(Uri.parse(m.getString("uri")), m.getString("name"), m.getLong("length"),
            m.getLong("start"), m.getLong("end"), m.getLong("offset"),
            (float) m.getDouble("speed"), (float) m.getDouble("volume"),
            (float) m.getDouble("pitch"));
      }
      stopAudition();
      releasePlayer();
      clips.clear();
      clips.addAll(loaded);
      music = newMusic;
      musicSelected = false;
      pendingPick = false;
      previewIsImage = false;
      imageView.setVisibility(View.GONE);
      videoUri = null;
      selectedClip = -1;
      refreshTimeline();
      status.setText("Project loaded. Press Play.");
    } catch (Exception e) {
      status.setText("Could not open the project: " + e.getMessage());
    }
  }

  private void askSaveName() {
    if (clips.isEmpty()) {
      status.setText("Add a clip before saving.");
      return;
    }
    final android.widget.EditText input = new android.widget.EditText(this);
    input.setSingleLine(true);
    input.setText("My edit");
    new android.app.AlertDialog.Builder(this)
        .setTitle("Save project")
        .setView(input)
        .setPositiveButton("Save", (dialog, which) -> {
          String name = input.getText().toString().trim().replace("/", "-");
          if (name.isEmpty()) name = "My edit";
          if (saveProject(new File(projectsDir(), name + ".json"))) {
            status.setText("Saved: " + name);
          }
        })
        .setNegativeButton("Cancel", null)
        .show();
  }

  private void showProjects() {
    final File[] files = projectsDir().listFiles();
    if (files == null || files.length == 0) {
      status.setText("No saved projects yet.");
      return;
    }
    String[] names = new String[files.length];
    for (int i = 0; i < files.length; i++) names[i] = files[i].getName().replace(".json", "");
    new android.app.AlertDialog.Builder(this)
        .setTitle("My projects")
        .setItems(names, (dialog, which) -> loadProject(files[which]))
        .setNegativeButton("Close", null)
        .show();
  }

  private void autoSave() {
    if (!clips.isEmpty()) saveProject(new File(projectsDir(), "Autosave.json"));
  }

  private void offerResume() {
    File auto = new File(projectsDir(), "Autosave.json");
    if (!auto.exists() || !clips.isEmpty()) return;
    new android.app.AlertDialog.Builder(this)
        .setTitle("Resume your last edit?")
        .setPositiveButton("Resume", (dialog, which) -> loadProject(auto))
        .setNegativeButton("Start fresh", null)
        .show();
  }

    private TextView previewText;

  private void syncPreview() {
    FrameLayout frame = (FrameLayout) playerView.getParent();
    if (previewText == null) {
      previewText = new TextView(this);
      previewText.setTypeface(Typeface.DEFAULT_BOLD);
      previewText.setGravity(Gravity.CENTER);
      frame.addView(previewText, new FrameLayout.LayoutParams(-1, -2));
    }
    Clip c = null;
    if (!musicSelected && sequenceMode && player != null) {
      int i = player.getCurrentMediaItemIndex();
      if (i < seqMap.size() && seqMap.get(i) < clips.size()) c = clips.get(seqMap.get(i));
    } else if (!musicSelected && !pendingPick && selectedClip >= 0 && selectedClip < clips.size()) {
      c = clips.get(selectedClip);
    }
    if (c == null || c.text.isEmpty()) {
      previewText.setVisibility(View.GONE);
    } else {
      previewText.setVisibility(View.VISIBLE);
      previewText.setText(c.text);
      previewText.setTextColor(c.textColor);
      previewText.setShadowLayer(6, 0, 0, c.textColor == Color.BLACK ? Color.WHITE : Color.BLACK);
      previewText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, frame.getHeight() * c.textSize);
      FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) previewText.getLayoutParams();
      lp.gravity = c.textPos == 0 ? Gravity.TOP : c.textPos == 1 ? Gravity.CENTER_VERTICAL : Gravity.BOTTOM;
      previewText.setLayoutParams(lp);
    }

    if (musicSelected) return;
    boolean playing = sequenceMode && player != null && player.isPlaying();
    long rel = music == null ? -1 : playheadTlMs - music.offsetMs;
    long pos = music == null ? 0 : music.trimStart + (long) (rel * music.speed);
    if (!playing || rel < 0 || pos >= music.trimEnd) {
      stopAudition();
      return;
    }
    MediaItem now = musicPlayer == null ? null : musicPlayer.getCurrentMediaItem();
    if (now == null || now.localConfiguration == null || !now.localConfiguration.uri.equals(music.uri)) {
      loadMusicAudition();
    }
    if (!musicPlayer.getPlayWhenReady()) {
      applyMusicParams();
      musicPlayer.seekTo(pos);
      musicPlayer.play();
    } else if (Math.abs(musicPlayer.getCurrentPosition() - pos) > 600) {
      musicPlayer.seekTo(pos);
    }
  }
  
  // ---------- Phone encoder limits ----------
  private void readLimits() {
    try {
      MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
      for (MediaCodecInfo info : list.getCodecInfos()) {
        if (!info.isEncoder()) continue;
        String name = info.getName();
        if (name.startsWith("OMX.google") || name.startsWith("c2.android")) continue;
        for (String t : info.getSupportedTypes()) {
          if (!t.equals("video/avc")) continue;
          MediaCodecInfo.VideoCapabilities vc =
              info.getCapabilitiesForType(t).getVideoCapabilities();
          maxBitrate = vc.getBitrateRange().getUpper();
          limitsText = "Phone encoder (H.264): up to "
              + vc.getSupportedWidths().getUpper() + "x" + vc.getSupportedHeights().getUpper()
              + ", max " + (maxBitrate / 1000000) + " Mbps";
          return;
        }
      }
      limitsText = "No hardware H.264 encoder found on this phone";
    } catch (Exception e) {
      limitsText = "Could not read the phone's encoder limits";
    }
  }

  // ---------- UI helpers ----------
  private Spinner makeSpinner(String[] labels) {
    Spinner s = new Spinner(this);
    s.setAdapter(new ArrayAdapter<>(this,
        android.R.layout.simple_spinner_dropdown_item, labels));
    return s;
  }

  private LinearLayout.LayoutParams wrap() {
    return new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
  }

  private LinearLayout.LayoutParams half() {
    return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
  }

  private void buildOverlay(FrameLayout parent) {
    float d = getResources().getDisplayMetrics().density;

    overlay = new LinearLayout(this);
    overlay.setOrientation(LinearLayout.VERTICAL);
    overlay.setGravity(Gravity.CENTER);
    overlay.setBackgroundColor(Color.parseColor("#F2101018"));
    overlay.setClickable(true);
    overlay.setVisibility(View.GONE);
    overlay.setPadding((int) (24 * d), (int) (24 * d), (int) (24 * d), (int) (24 * d));

    ovTitle = new TextView(this);
    ovTitle.setTextColor(Color.WHITE);
    ovTitle.setTextSize(26);
    ovTitle.setTypeface(Typeface.DEFAULT_BOLD);
    ovTitle.setGravity(Gravity.CENTER);
    overlay.addView(ovTitle, wrap());

    FrameLayout ringBox = new FrameLayout(this);
    int size = (int) (220 * d);
    ring = new RingView(this);
    ringBox.addView(ring, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
    ovPercent = new TextView(this);
    ovPercent.setTextColor(Color.WHITE);
    ovPercent.setTextSize(34);
    ovPercent.setTypeface(Typeface.DEFAULT_BOLD);
    ringBox.addView(ovPercent, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    LinearLayout.LayoutParams rb = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    rb.topMargin = (int) (28 * d);
    rb.bottomMargin = (int) (28 * d);
    overlay.addView(ringBox, rb);

    ovDetail = new TextView(this);
    ovDetail.setTextColor(Color.parseColor("#C8C8D8"));
    ovDetail.setTextSize(16);
    ovDetail.setGravity(Gravity.CENTER);
    overlay.addView(ovDetail, wrap());

    ovTime = new TextView(this);
    ovTime.setTextColor(Color.parseColor("#8888A0"));
    ovTime.setTextSize(14);
    ovTime.setGravity(Gravity.CENTER);
    ovTime.setPadding(0, (int) (8 * d), 0, (int) (24 * d));
    overlay.addView(ovTime, wrap());

    ovButton = new Button(this);
    overlay.addView(ovButton, wrap());
    ovButton.setOnClickListener(v -> onOverlayButton());

    parent.addView(overlay, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
  }

  private void showOverlayExporting(String summary) {
    overlayFinished = false;
    ovTitle.setText("Exporting");
    ovPercent.setText("...");
    ovDetail.setText(summary + "\nKeep the app open until it finishes.");
    ovTime.setText("Time: 0s");
    ovButton.setText("Cancel");
    ring.setProgress(0f, false);
    overlay.setVisibility(View.VISIBLE);
  }

  private void showOverlayDone(String size, String actual) {
    exporting = false;
    overlayFinished = true;
    ring.setProgress(1f, true);
    ovTitle.setText("Done!");
    ovPercent.setText("100%");
    String text = "Saved to Movies/EasyFlow\nSize: " + size;
    if (!actual.isEmpty()) text += "\n" + actual;
    if (!adjustNote.isEmpty()) text += "\n\nYour phone needed changes:\n" + adjustNote;
    ovDetail.setText(text);
    ovButton.setText("Close");
  }

  private void showOverlayError(String message) {
    exporting = false;
    overlayFinished = true;
    ring.setProgress(0f, true);
    ovTitle.setText("Export failed");
    ovPercent.setText("!");
    ovDetail.setText(message);
    ovButton.setText("Close");
  }

  private void onOverlayButton() {
    if (!overlayFinished) {
      exporting = false;
      if (transformer != null) transformer.cancel();
      if (currentOut != null) currentOut.delete();
      cleanupTemp();
      status.setText("Export cancelled.");
    }
    overlay.setVisibility(View.GONE);
    restorePreview();
  }

  private void showTimes() {
    status.setText("Start: " + (startMs / 1000.0) + "s   End: " + (endMs / 1000.0)
        + "s   Clips in project: " + clips.size());
  }

  private void refreshTimeline() {
    timeline.setData(clips, selectedClip);
    if (musicLane != null) musicLane.setData(clips, music, musicSelected);
    long total = 0;
    for (Clip c : clips) total += (long) (c.durationMs() / c.speed);
    String sel = "";
    if (musicSelected) sel = "   |   Music selected";
    else if (selectedClip >= 0) sel = "   |   Clip " + (selectedClip + 1) + " selected";
    timelineInfo.setText("Timeline: " + clips.size() + " clip(s), "
        + String.format(java.util.Locale.US, "%.1f", total / 1000.0) + "s total after speed" + sel);
  }

  // ---------- Speed, volume and pitch controls ----------
  private int indexOf(float[] values, float v) {
    for (int i = 0; i < values.length; i++) {
      if (Math.abs(values[i] - v) < 0.001f) return i;
    }
    return 0;
  }

  private void syncControls(float speed, float volume, float pitch) {
    speedSpinner.setSelection(indexOf(SPEED_VALUES, speed));
    volumeSpinner.setSelection(indexOf(VOLUME_VALUES, volume));
    pitchCheck.setChecked(speed != 1f && pitch == speed);
  }

  // The controls edit the selected music, or the selected clip.
  // With nothing selected they only affect the preview and the next clip you add.
  private void onParamsChanged() {
    float sp = SPEED_VALUES[speedSpinner.getSelectedItemPosition()];
    float vol = VOLUME_VALUES[volumeSpinner.getSelectedItemPosition()];
    float pitch = pitchCheck.isChecked() ? sp : 1f;
    if (musicSelected && music != null) {
      music = music.withParams(sp, vol, pitch);
      refreshTimeline();
      applyMusicParams();
      return;
    }
    if (selectedClip >= 0 && selectedClip < clips.size() && !clips.get(selectedClip).isImage) {
      clips.set(selectedClip, clips.get(selectedClip).withParams(sp, vol, pitch));
      refreshTimeline();
    }
    applyPreviewParams();
  }

  // ---------- Music ----------
  private long readDuration(Uri uri) {
    try {
      MediaMetadataRetriever r = new MediaMetadataRetriever();
      r.setDataSource(this, uri);
      String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
      r.release();
      if (d != null) return Long.parseLong(d);
    } catch (Exception e) {
      // ignore
    }
    return 180000;
  }

  private String displayName(Uri uri) {
    try (android.database.Cursor cur = getContentResolver().query(uri, null, null, null, null)) {
      if (cur != null && cur.moveToFirst()) {
        int i = cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
        if (i >= 0) return cur.getString(i);
      }
    } catch (Exception e) {
      // ignore
    }
    return "music";
  }

  private void selectMusic() {
    if (music == null) return;
    exitSequence();
    if (player != null) player.pause();
    musicSelected = true;
    selectedClip = -1;
    refreshTimeline();
    syncControls(music.speed, music.volume, music.pitch);
    loadMusicAudition();
    status.setText("Music selected. Seek bar and Play listen to the song. "
        + "Set start / Set end trim it. Place here moves its start to the timeline playhead.");
  }

  private void loadMusicAudition() {
    if (music == null) return;
    if (musicPlayer == null) musicPlayer = new ExoPlayer.Builder(this).build();
    musicPlayer.setMediaItem(MediaItem.fromUri(music.uri));
    musicPlayer.prepare();
    musicPlayer.seekTo(music.trimStart);
    applyMusicParams();
    musicPlayer.setPlayWhenReady(false);
  }

  private void applyMusicParams() {
    if (musicPlayer == null || music == null) return;
    float pitch = Math.max(0.1f, Math.min(8f, music.pitch));
    musicPlayer.setPlaybackParameters(new PlaybackParameters(music.speed, pitch));
    musicPlayer.setVolume(Math.min(1f, music.volume));
  }

  private void stopAudition() {
    if (musicPlayer != null) musicPlayer.pause();
  }

  private void toggleAudition() {
    if (music == null) return;
    if (musicPlayer == null) loadMusicAudition();
    if (musicPlayer == null) return;
    if (musicPlayer.isPlaying()) {
      musicPlayer.pause();
    } else {
      if (musicPlayer.getPlaybackState() == Player.STATE_ENDED) musicPlayer.seekTo(music.trimStart);
      musicPlayer.play();
    }
  }

  private void trimMusic(boolean isStart) {
    if (music == null || musicPlayer == null) return;
    long p = Math.max(0, Math.min(music.durationMs, musicPlayer.getCurrentPosition()));
    long s = music.trimStart;
    long e = music.trimEnd;
    if (isStart) {
      if (p >= music.durationMs - 200) {
        status.setText("The start has to be earlier in the song.");
        return;
      }
      s = p;
      if (e <= s + 200) e = music.durationMs;
    } else {
      if (p <= s + 200) {
        status.setText("The end has to be after the start.");
        return;
      }
      e = p;
    }
    music = music.withTrim(s, e);
    refreshTimeline();
    status.setText("Music trim: " + fmt(s) + " to " + fmt(e));
  }

  // ---------- Preview ----------
  private boolean isImageUri(Uri uri) {
    String type = getContentResolver().getType(uri);
    return type != null && type.startsWith("image/");
  }

  @Override
  protected void onActivityResult(int req, int res, Intent data) {
    super.onActivityResult(req, res, data);
    if (req == PICK_MUSIC && res == RESULT_OK && data != null && data.getData() != null) {
      Uri u = data.getData();
      long dur = readDuration(u);
      music = new Music(u, displayName(u), dur, 0, dur, 0, 1f, 1f, 1f);
      selectMusic();
      return;
    }
    if (req == PICK && res == RESULT_OK && data != null && data.getData() != null) {
      videoUri = data.getData();
      pendingPick = true;
      musicSelected = false;
      stopAudition();
      selectedClip = -1;
      refreshTimeline();
      startMs = 0;
      endMs = 0;
      if (isImageUri(videoUri)) {
        showImage(videoUri);
        status.setText("Image loaded. Tap Add clip (images last 3 seconds). Clips: " + clips.size());
      } else {
        loadVideo(videoUri, true);
        status.setText("Trim if you want, then tap Add clip. Clips in project: " + clips.size());
      }
    }
  }

  private void ensurePlayer() {
    if (player != null) return;
    player = new ExoPlayer.Builder(this).build();
    playerView.setPlayer(player);
    player.addListener(new Player.Listener() {
      @Override
      public void onMediaItemTransition(MediaItem mediaItem, int reason) {
        if (sequenceMode) applySequenceParams();
      }
    });
  }

  private void showImage(Uri uri) {
    sequenceMode = false;
    if (player != null) player.pause();
    previewIsImage = true;
    imageView.setImageURI(uri);
    imageView.setVisibility(View.VISIBLE);
    timeText.setText("Image");
  }

  private void loadVideo(Uri uri, boolean autoplay) {
    sequenceMode = false;
    previewIsImage = false;
    imageView.setVisibility(View.GONE);
    ensurePlayer();
    player.setMediaItem(MediaItem.fromUri(uri));
    player.prepare();
    loadedUri = uri;
    applyPreviewParams();
    player.setPlayWhenReady(autoplay);
  }

  // Preview speed, pitch and volume follow the controls
  private void applyPreviewParams() {
    if (player == null) return;
    if (sequenceMode) {
      applySequenceParams();
      return;
    }
    float sp = SPEED_VALUES[speedSpinner.getSelectedItemPosition()];
    float pitch = pitchCheck.isChecked() ? sp : 1f;
    pitch = Math.max(0.1f, Math.min(8f, pitch));
    player.setPlaybackParameters(new PlaybackParameters(sp, pitch));
    player.setVolume(Math.min(1f, VOLUME_VALUES[volumeSpinner.getSelectedItemPosition()]));
  }

  // ---------- Playing the whole timeline ----------
  private long clipTlMs(Clip c) {
    return (long) (c.durationMs() / c.speed);
  }

  private long sequenceTotalMs() {
    long total = 0;
    for (int ci : seqMap) {
      if (ci < clips.size()) total += clipTlMs(clips.get(ci));
    }
    return total;
  }

  private void onPlayPressed() {
    if (musicSelected) {
      toggleAudition();
      return;
    }
    if (pendingPick) {
      togglePlayer();
      return;
    }
    if (clips.isEmpty()) {
      status.setText("Pick a video, then tap Add clip.");
      return;
    }
    if (sequenceMode && player != null) {
      togglePlayer();
      return;
    }
    playTimeline();
  }

  private void togglePlayer() {
    if (player == null || previewIsImage) return;
    if (player.isPlaying()) {
      player.pause();
    } else {
      if (player.getPlaybackState() == Player.STATE_ENDED) {
        if (sequenceMode) player.seekTo(0, 0);
        else player.seekTo(0);
      }
      player.play();
    }
  }

  // Plays all video clips in order, starting from the selected clip
  private void playTimeline() {
    List<MediaItem> items = new ArrayList<>();
    seqMap.clear();
    int skipped = 0;
    for (int i = 0; i < clips.size(); i++) {
      Clip c = clips.get(i);
      if (c.isImage) {
        skipped++;
        continue;
      }
      items.add(c.item());
      seqMap.add(i);
    }
    if (items.isEmpty()) {
      status.setText("Only images in the timeline. Add a video clip to play.");
      return;
    }

    int startItem = 0;
    long startPos = 0;
    if (selectedClip >= 0 && selectedClip < clips.size()) {
      int k = seqMap.indexOf(selectedClip);
      if (k >= 0) {
        startItem = k;
        Clip sc = clips.get(selectedClip);
        if (player != null && !previewIsImage && sc.uri.equals(loadedUri)) {
          startPos = Math.max(0, Math.min(sc.durationMs() - 1,
              player.getCurrentPosition() - sc.srcStart));
        }
      }
    }

    stopAudition();
    previewIsImage = false;
    imageView.setVisibility(View.GONE);
    ensurePlayer();
    sequenceMode = true;
    loadedUri = null;
    player.setMediaItems(items);
    player.prepare();
    player.seekTo(startItem, startPos);
    applySequenceParams();
    player.play();
    status.setText("Playing the timeline."
        + (skipped > 0 ? " Images are skipped in the preview for now (they still export)." : "")
        + " Music is not in the preview yet.");
  }

  private void applySequenceParams() {
    if (player == null || !sequenceMode) return;
    int idx = player.getCurrentMediaItemIndex();
    if (idx < 0 || idx >= seqMap.size()) return;
    int ci = seqMap.get(idx);
    if (ci >= clips.size()) return;
    Clip c = clips.get(ci);
    float pitch = Math.max(0.1f, Math.min(8f, c.pitch));
    player.setPlaybackParameters(new PlaybackParameters(c.speed, pitch));
    player.setVolume(Math.min(1f, c.volume));
  }

  private void seekSequence(long tlMs) {
    if (player == null) return;
    long acc = 0;
    for (int k = 0; k < seqMap.size(); k++) {
      int ci = seqMap.get(k);
      if (ci >= clips.size()) break;
      Clip c = clips.get(ci);
      long dur = clipTlMs(c);
      if (tlMs < acc + dur || k == seqMap.size() - 1) {
        long within = (long) ((tlMs - acc) * c.speed);
        within = Math.max(0, Math.min(c.durationMs() - 1, within));
        player.seekTo(k, within);
        return;
      }
      acc += dur;
    }
  }

  private void exitSequence() {
    if (sequenceMode) {
      sequenceMode = false;
      if (player != null) player.pause();
    }
  }

  private void followPlayhead() {
    if (player == null || !player.isPlaying()) return;
    float x = timeline.playheadX();
    if (x < 0) return;
    int w = getResources().getDisplayMetrics().widthPixels;
    int sx = tlScroll.getScrollX();
    if (x < sx + w * 0.15f || x > sx + w * 0.85f) {
      tlScroll.smoothScrollTo((int) Math.max(0, x - w * 0.3f), 0);
    }
  }

  // Tapping a block in the timeline shows that clip in the preview
  private void showClip(Clip c) {
    pendingPick = false;
    syncControls(c.speed, c.volume, c.pitch);
    videoUri = c.uri;
    if (c.isImage) {
      showImage(c.uri);
      return;
    }
    if (player == null || !c.uri.equals(loadedUri) || previewIsImage) {
      loadVideo(c.uri, false);
    } else {
      sequenceMode = false;
      player.pause();
    }
    player.seekTo(c.srcStart);
    status.setText("Clip " + (selectedClip + 1) + " covers "
        + fmt(c.srcStart) + " to " + fmt(c.srcEnd)
        + ". Press Play to play from here, or drag the seek bar and tap Split.");
  }

  private void releasePlayer() {
    sequenceMode = false;
    if (player != null) {
      playerView.setPlayer(null);
      player.release();
      player = null;
      loadedUri = null;
    }
  }

  private void restorePreview() {
    if (videoUri == null || player != null || previewIsImage) return;
    loadVideo(videoUri, false);
  }

  // ---------- Clips ----------
  private void addCurrentClip() {
    if (videoUri == null) {
      status.setText("Pick a video or image first");
      return;
    }
    exitSequence();
    pendingPick = false;
    musicSelected = false;
    stopAudition();
    float speed = SPEED_VALUES[speedSpinner.getSelectedItemPosition()];
    float volume = VOLUME_VALUES[volumeSpinner.getSelectedItemPosition()];
    float pitch = pitchCheck.isChecked() ? speed : 1f;

    boolean image = previewIsImage;
    long s;
    long e;
    if (image) {
      s = 0;
      e = IMAGE_MS;
      speed = 1f;
      pitch = 1f;
    } else {
      long dur = player != null ? player.getDuration() : 0;
      if (dur <= 0 || dur == C.TIME_UNSET || dur > 36000000L) dur = 3000;
      boolean trimmed = endMs > startMs;
      s = trimmed ? startMs : 0;
      e = trimmed ? endMs : dur;
    }
    clips.add(new Clip(videoUri, s, e, image, speed, volume, pitch));
    selectedClip = clips.size() - 1;
    refreshTimeline();
    startMs = 0;
    endMs = 0;
    status.setText((image ? "Image" : "Clip") + " added. Clips in project: " + clips.size()
        + ". Press Play to play the timeline, or pick the next one.");
  }

  // Splits the clip under the playhead
  private void splitSelected() {
    if (selectedClip < 0 || selectedClip >= clips.size()) {
      status.setText("Tap a clip in the timeline first.");
      return;
    }
    int ci = selectedClip;
    long p;
    if (sequenceMode && player != null) {
      int idx = player.getCurrentMediaItemIndex();
      if (idx < 0 || idx >= seqMap.size() || seqMap.get(idx) >= clips.size()) {
        status.setText("Pause on the moment you want to split, then tap Split.");
        return;
      }
      ci = seqMap.get(idx);
      p = clips.get(ci).srcStart + player.getCurrentPosition();
    } else {
      Clip sc = clips.get(ci);
      if (sc.isImage) {
        status.setText("Images can't be split.");
        return;
      }
      if (player == null || previewIsImage || !sc.uri.equals(loadedUri)) {
        status.setText("Tap the clip again so its video loads in the preview, then drag to the split point.");
        return;
      }
      p = player.getCurrentPosition();
    }
    Clip c = clips.get(ci);
    if (c.isImage) {
      status.setText("Images can't be split.");
      return;
    }
    if (p <= c.srcStart + 100 || p >= c.srcEnd - 100) {
      status.setText("Move the playhead inside the clip (" + fmt(c.srcStart) + " to "
          + fmt(c.srcEnd) + ") and try again.");
      return;
    }
    exitSequence();
    clips.set(ci, c.withRange(c.srcStart, p));
    clips.add(ci + 1, c.withRange(p, c.srcEnd));
    selectedClip = ci;
    refreshTimeline();
    status.setText("Split at " + fmt(p) + ". Clips in project: " + clips.size());
  }

  // ---------- Export ----------
  private void exportProject() {
    if (clips.isEmpty()) {
      status.setText("No clips yet. Pick a video or image and tap Add clip.");
      return;
    }
    final int height = QUALITY_HEIGHTS[quality.getSelectedItemPosition()];
    final float fps = FPS_VALUES[fpsSpinner.getSelectedItemPosition()];
    final int bitrate = BITRATES[bitrateSpinner.getSelectedItemPosition()];
    final String label = QUALITY_LABELS[quality.getSelectedItemPosition()];

    if (bitrate > 0 && maxBitrate > 0 && bitrate > maxBitrate) {
      status.setText("Your phone's encoder allows at most " + (maxBitrate / 1000000)
          + " Mbps. Pick a lower bitrate.");
      return;
    }

    final String summary = clips.size() + " clip(s)\n" + label + "  |  "
        + FPS_LABELS[fpsSpinner.getSelectedItemPosition()] + "  |  "
        + BITRATE_LABELS[bitrateSpinner.getSelectedItemPosition()];

    // Free the video player so the phone's encoder has room to start.
    stopAudition();
    releasePlayer();
    cleanupTemp();
    adjustNote = "";
    showOverlayExporting(summary);
    exportStart = System.currentTimeMillis();
    startExport(height, fps, bitrate, label, 0);
  }

  private long totalMs() {
    long total = 0;
    for (Clip c : clips) total += (long) (c.durationMs() / c.speed);
    return total;
  }

  private File silenceFile;

  private void cleanupTemp() {
    for (File f : tempFiles) f.delete();
    tempFiles.clear();
    if (silenceFile != null) {
      silenceFile.delete();
      silenceFile = null;
    }
  }

  // A silent WAV file of the given length, used to delay the music
  private File makeSilence(long ms) throws java.io.IOException {
    int rate = 16000;
    int dataBytes = (int) (ms * rate / 1000) * 2;
    File f = new File(getCacheDir(), "silence_" + ms + ".wav");
    try (java.io.FileOutputStream os = new java.io.FileOutputStream(f)) {
      java.nio.ByteBuffer h = java.nio.ByteBuffer.allocate(44)
          .order(java.nio.ByteOrder.LITTLE_ENDIAN);
      java.nio.charset.Charset ascii = java.nio.charset.StandardCharsets.US_ASCII;
      h.put("RIFF".getBytes(ascii));
      h.putInt(36 + dataBytes);
      h.put("WAVE".getBytes(ascii));
      h.put("fmt ".getBytes(ascii));
      h.putInt(16);
      h.putShort((short) 1);
      h.putShort((short) 1);
      h.putInt(rate);
      h.putInt(rate * 2);
      h.putShort((short) 2);
      h.putShort((short) 16);
      h.put("data".getBytes(ascii));
      h.putInt(dataBytes);
      os.write(h.array());
      byte[] zeros = new byte[8192];
      int left = dataBytes;
      while (left > 0) {
        int n = Math.min(left, zeros.length);
        os.write(zeros, 0, n);
        left -= n;
      }
    }
    return f;
  }
  
  // One clip with all its effects (speed, pitch, volume, frame rate, size)
  private EditedMediaItem buildItem(Clip clip, float fps, boolean useFps, int height) {
    List<Effect> videoEffects = new ArrayList<>();
    List<AudioProcessor> audioEffects = new ArrayList<>();

    if (!clip.isImage) {
      if (clip.speed != 1f) {
        android.util.Pair<AudioProcessor, Effect> pair =
            Effects.createExperimentalSpeedChangingEffect(new ConstantSpeed(clip.speed));
        audioEffects.add(pair.first);
        videoEffects.add(pair.second);
      }
      if (clip.pitch != 1f) {
        SonicAudioProcessor pitchProcessor = new SonicAudioProcessor();
        pitchProcessor.setPitch(clip.pitch);
        audioEffects.add(pitchProcessor);
      }
      if (clip.volume != 1f) {
        ChannelMixingAudioProcessor mixer = new ChannelMixingAudioProcessor();
        mixer.putChannelMixingMatrix(ChannelMixingMatrix.create(1, 1).scaleBy(clip.volume));
        mixer.putChannelMixingMatrix(ChannelMixingMatrix.create(2, 2).scaleBy(clip.volume));
        audioEffects.add(mixer);
      }
    }
    if (fps > 0 && useFps) videoEffects.add(FrameDropEffect.createDefaultFrameDropEffect(fps));
    if (height > 0) videoEffects.add(Presentation.createForHeight(height));

        addTextOverlay(videoEffects, clip, height);
    
    EditedMediaItem.Builder eb = new EditedMediaItem.Builder(clip.item());
    if (clip.isImage) {
      eb.setDurationUs(clip.durationMs() * 1000L);
      eb.setFrameRate(30);
    }
    if (!videoEffects.isEmpty() || !audioEffects.isEmpty()) {
      eb.setEffects(new Effects(audioEffects, videoEffects));
    }
    return eb.build();
  }

  // The video items, plus the music track under them if there is one
  private Composition buildComposition(List<EditedMediaItem> items, long totalMillis) {
    EditedMediaItemSequence videoSequence = new EditedMediaItemSequence(items);
    if (music == null || music.offsetMs >= totalMillis) {
      return new Composition.Builder(videoSequence).build();
    }

    // Use only as much of the song as fits before the video ends
    long room = totalMillis - music.offsetMs;
    long srcLen = music.trimEnd - music.trimStart;
    long usable = Math.min(srcLen, (long) (room * music.speed));
    if (usable < 500) {
      return new Composition.Builder(videoSequence).build();
    }

    MediaItem.Builder mb = new MediaItem.Builder().setUri(music.uri);
    mb.setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
        .setStartPositionMs(music.trimStart)
        .setEndPositionMs(music.trimStart + usable)
        .build());
    EditedMediaItem.Builder musicItem = new EditedMediaItem.Builder(mb.build());
    musicItem.setRemoveVideo(true);

    List<AudioProcessor> fx = new ArrayList<>();
    if (music.speed != 1f) {
      android.util.Pair<AudioProcessor, Effect> pair =
          Effects.createExperimentalSpeedChangingEffect(new ConstantSpeed(music.speed));
      fx.add(pair.first);
    }
    if (music.pitch != 1f) {
      SonicAudioProcessor musicPitch = new SonicAudioProcessor();
      musicPitch.setPitch(music.pitch);
      fx.add(musicPitch);
    }
    if (music.volume != 1f) {
      ChannelMixingAudioProcessor musicMixer = new ChannelMixingAudioProcessor();
      musicMixer.putChannelMixingMatrix(ChannelMixingMatrix.create(1, 1).scaleBy(music.volume));
      musicMixer.putChannelMixingMatrix(ChannelMixingMatrix.create(2, 2).scaleBy(music.volume));
      fx.add(musicMixer);
    }
    if (!fx.isEmpty()) {
      musicItem.setEffects(new Effects(fx, new ArrayList<Effect>()));
    }

      List<EditedMediaItem> musicItems = new ArrayList<>();
    if (music.offsetMs > 0) {
      try {
        silenceFile = makeSilence(music.offsetMs);
        musicItems.add(new EditedMediaItem.Builder(
            MediaItem.fromUri(Uri.fromFile(silenceFile))).build());
      } catch (Exception e) {
        // could not make the silence, so the music will start at 0:00
      }
    }
    musicItems.add(musicItem.build());
    EditedMediaItemSequence musicSequence = new EditedMediaItemSequence(musicItems);
    
    return new Composition.Builder(videoSequence, musicSequence).build();
  }

  private DefaultEncoderFactory buildEncoder(boolean fallback, int bitrate, boolean cbr) {
    DefaultEncoderFactory.Builder ef = new DefaultEncoderFactory.Builder(this)
        .setEnableFallback(fallback);
    if (bitrate > 0) {
      VideoEncoderSettings.Builder vb = new VideoEncoderSettings.Builder().setBitrate(bitrate);
      if (cbr) vb.setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
      ef.setRequestedVideoEncoderSettings(vb.build());
    }
    return ef.build();
  }

  // attempt 0: exactly what you asked for
  // attempt 1: same, but without the fixed-bitrate mode
  // attempt 2: let the phone pick the nearest bitrate/size it accepts
  // attempt 3: also leave the frame rate unchanged
  // If the export gets stuck, safe mode renders clip by clip and joins them.
  private void startExport(final int height, final float fps, final int bitrate,
                           final String label, final int attempt) {
    currentOut = new File(getCacheDir(), "project_" + System.currentTimeMillis() + ".mp4");
    final File out = currentOut;

    final boolean cbr = attempt == 0 && bitrate > 0;
    final boolean fallback = attempt >= 2;
    final int useBitrate = attempt >= 2 ? 0 : bitrate;
    final boolean useFps = attempt < 3;

    List<EditedMediaItem> items = new ArrayList<>();
    for (Clip clip : clips) items.add(buildItem(clip, fps, useFps, height));
    Composition composition = buildComposition(items, totalMs());

    transformer = new Transformer.Builder(this)
        .setEncoderFactory(buildEncoder(fallback, useBitrate, cbr))
        .setMaxDelayBetweenMuxerSamplesMs(30000)
        .addListener(new Transformer.Listener() {
          @Override
          public void onCompleted(Composition c, ExportResult result) {
            exporting = false;
            saveToGallery(out, sizeOf(out), describe(result));
          }

          @Override
          public void onError(Composition c, ExportResult result, ExportException e) {
            out.delete();
            String code = e.getErrorCodeName();
            if (code.contains("MUXING_TIMEOUT")) {
              adjustNote += "- The export got stuck, so clips were rendered one by one (safe mode)\n";
              startSafeExport(height, fps, bitrate, label);
              return;
            }
            boolean retryable = code.contains("FORMAT_UNSUPPORTED") || code.contains("INIT_FAILED");
            if (retryable && attempt < 3) {
              if (attempt == 1) adjustNote += "- Bitrate set to automatic\n";
              if (attempt == 2) adjustNote += "- Frame rate left unchanged\n";
              ovDetail.setText("Your phone rejected those settings. Trying a safer setup ("
                  + (attempt + 1) + " of 3)...");
              startExport(height, fps, bitrate, label, attempt + 1);
              return;
            }
            showOverlayError(friendlyError(e, label));
          }
        })
        .build();

    exporting = true;
    handler.removeCallbacks(poll);
    handler.post(poll);
    transformer.start(composition, out.getAbsolutePath());
  }

  // ---------- Safe mode: one clip at a time, then join ----------
  private void startSafeExport(final int height, final float fps, final int bitrate,
                               final String label) {
    cleanupTemp();
    renderNext(0, height, fps, bitrate, label);
  }

  private void renderNext(final int index, final int height, final float fps,
                          final int bitrate, final String label) {
    if (index >= clips.size()) {
      joinRendered(bitrate, label);
      return;
    }
    final File part = new File(getCacheDir(),
        "part_" + index + "_" + System.currentTimeMillis() + ".mp4");
    tempFiles.add(part);
    ovDetail.setText("Safe mode: rendering clip " + (index + 1) + " of " + clips.size() + "...");

    EditedMediaItem item = buildItem(clips.get(index), fps, true, height);
    Composition comp = new Composition.Builder(
        new EditedMediaItemSequence(java.util.Collections.singletonList(item))).build();

    transformer = new Transformer.Builder(this)
        .setEncoderFactory(buildEncoder(true, bitrate, false))
        .setMaxDelayBetweenMuxerSamplesMs(60000)
        .addListener(new Transformer.Listener() {
          @Override
          public void onCompleted(Composition c, ExportResult result) {
            renderNext(index + 1, height, fps, bitrate, label);
          }

          @Override
          public void onError(Composition c, ExportResult result, ExportException e) {
            cleanupTemp();
            showOverlayError("Safe mode failed on clip " + (index + 1) + ".\n\n"
                + friendlyError(e, label));
          }
        })
        .build();

    exporting = true;
    handler.removeCallbacks(poll);
    handler.post(poll);
    transformer.start(comp, part.getAbsolutePath());
  }

  private void joinRendered(final int bitrate, final String label) {
    ovDetail.setText("Safe mode: joining the clips...");
    currentOut = new File(getCacheDir(), "project_" + System.currentTimeMillis() + ".mp4");
    final File out = currentOut;

    List<EditedMediaItem> items = new ArrayList<>();
    for (File f : tempFiles) {
      items.add(new EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(f))).build());
    }
    Composition comp = buildComposition(items, totalMs());

    transformer = new Transformer.Builder(this)
        .setEncoderFactory(buildEncoder(true, bitrate, false))
        .setMaxDelayBetweenMuxerSamplesMs(60000)
        .addListener(new Transformer.Listener() {
          @Override
          public void onCompleted(Composition c, ExportResult result) {
            exporting = false;
            cleanupTemp();
            saveToGallery(out, sizeOf(out), describe(result));
          }

          @Override
          public void onError(Composition c, ExportResult result, ExportException e) {
            out.delete();
            cleanupTemp();
            showOverlayError("Safe mode failed while joining the clips.\n\n"
                + friendlyError(e, label));
          }
        })
        .build();

    exporting = true;
    handler.removeCallbacks(poll);
    handler.post(poll);
    transformer.start(comp, out.getAbsolutePath());
  }

  private String describe(ExportResult r) {
    String s = "";
    if (r.durationMs > 0 && r.videoFrameCount > 0) {
      s += String.format(java.util.Locale.US, "%.1f fps",
          r.videoFrameCount * 1000.0 / r.durationMs);
    }
    if (r.averageVideoBitrate > 0) {
      s += (s.isEmpty() ? "" : "  |  ")
          + String.format(java.util.Locale.US, "%.1f Mbps", r.averageVideoBitrate / 1000000.0);
    }
    return s.isEmpty() ? "" : "Actual: " + s;
  }

  private String sizeOf(File f) {
    try {
      MediaMetadataRetriever r = new MediaMetadataRetriever();
      r.setDataSource(f.getAbsolutePath());
      String w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
      String h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
      String rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
      r.release();
      if ("90".equals(rot) || "270".equals(rot)) return h + "x" + w;
      return w + "x" + h;
    } catch (Exception e) {
      return "unknown size";
    }
  }

  private String friendlyError(ExportException e, String label) {
    String code = e.getErrorCodeName();
    String msg;
    if (code.contains("INIT_FAILED")) {
      msg = "The phone's encoder couldn't start. It may be busy or low on memory. "
          + "Close other apps and try again.";
    } else if (code.contains("FORMAT_UNSUPPORTED")) {
      msg = "Your phone doesn't support " + label
          + " even after trying safer settings. Try a lower quality.";
    } else if (code.contains("DECOD")) {
      msg = "Your phone can't read one of these files (format not supported).";
    } else if (code.contains("MUXING_TIMEOUT")) {
      msg = "The export got stuck for too long. Try a lower quality or fewer clips.";
    } else {
      msg = "Something went wrong during export.";
    }
    return msg + "\n\nCode: " + code;
  }

  private void saveToGallery(File file, String size, String actual) {
    runOnUiThread(() -> ovDetail.setText("Saving to gallery..."));
    new Thread(() -> {
      try {
        ContentResolver cr = getContentResolver();
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Video.Media.DISPLAY_NAME, "EasyFlow_" + System.currentTimeMillis() + ".mp4");
        cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        cv.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/EasyFlow");
        Uri dest = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
        try (InputStream in = new FileInputStream(file);
             OutputStream os = cr.openOutputStream(dest)) {
          byte[] buf = new byte[8192];
          int n;
          while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
        file.delete();
        runOnUiThread(() -> {
          showOverlayDone(size, actual);
          status.setText("Done! Saved to Movies/EasyFlow (" + size + ")");
        });
      } catch (Exception e) {
        runOnUiThread(() -> showOverlayError("Save failed: " + e.getMessage()));
      }
    }).start();
  }

  @Override
  protected void onStop() {
    super.onStop();
        autoSave();
    if (player != null) player.pause();
    if (musicPlayer != null) musicPlayer.pause();
  }

  @Override
  protected void onDestroy() {
    super.onDestroy();
    exporting = false;
    handler.removeCallbacksAndMessages(null);
    if (transformer != null) transformer.cancel();
    cleanupTemp();
    if (player != null) player.release();
    if (musicPlayer != null) musicPlayer.release();
  }
}
