package app.lumen.salon;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.util.EnumMap;
import java.util.Map;

import app.lumen.salon.core.AtvRemote;

/** Écran affiché sur la télé : comment ouvrir la télécommande sur l'iPhone. */
public final class MainActivity extends Activity {
    private static final int BG = 0xFF1A0B12, SURFACE = 0xFF2D1520, T1 = 0xFFF3E7D3, T2 = 0xFFB9A08F,
            T3 = 0xFF8A6F68, GOLD = 0xFFC9A45C, GREEN = 0xFF6CC48C, RED = 0xFFE4572E;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Typeface sans, sansBold, serif;
    private ImageView qr;
    private TextView url, status, direct;
    private String shownUrl;

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            update();
            ui.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        SalonService.start(this);
        sans = font("static/sans.ttf", Typeface.SANS_SERIF);
        sansBold = font("static/sans-semibold.ttf", Typeface.DEFAULT_BOLD);
        serif = font("static/serif.ttf", Typeface.SERIF);
        setContentView(build());
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.post(refresh);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(refresh);
        super.onPause();
    }

    private View build() {
        FrameLayout root = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF3A1A2A, 0xFF24101A, BG});
        root.setBackground(bg);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(72), dp(48), dp(72), dp(48));
        root.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = text("Salon", 64, T1, serif);
        left.addView(title);
        TextView sub = text("La télécommande de la télé, sur ton iPhone", 20, T2, sans);
        sub.setPadding(0, dp(2), 0, dp(28));
        left.addView(sub);

        left.addView(step("1", "Scanne ce code avec l'appareil photo de l'iPhone"));
        url = text("", 17, T2, sans);
        url.setPadding(dp(44), dp(2), 0, dp(14));
        left.addView(url);
        left.addView(step("2", "Dans Safari : Partager → « Sur l'écran d'accueil »"));
        View gap = new View(this);
        left.addView(gap, new LinearLayout.LayoutParams(1, dp(14)));
        left.addView(step("3", "La première fois, touche « Afficher le code » sur l'iPhone et tape le code qui apparaît ici"));

        status = text("", 18, T2, sansBold);
        status.setPadding(0, dp(30), 0, 0);
        left.addView(status);
        direct = text("", 14, T3, sans);
        direct.setPadding(0, dp(6), 0, 0);
        left.addView(direct);

        FrameLayout card = new FrameLayout(this);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.WHITE);
        cardBg.setCornerRadius(dp(22));
        card.setBackground(cardBg);
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        qr = new ImageView(this);
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        card.addView(qr, new FrameLayout.LayoutParams(dp(250), dp(250)));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.leftMargin = dp(48);
        row.addView(card, cardLp);
        return root;
    }

    private void update() {
        SalonService s = SalonService.running;
        if (s == null) SalonService.start(this);
        String ip = Net.ip(this);
        String link = ip == null ? null : "http://" + ip + ":" + SalonService.HTTP_PORT + "/";
        if (link == null) {
            url.setText("La télé n'est connectée à aucun réseau.");
            qr.setImageBitmap(null);
            shownUrl = null;
        } else {
            SpannableStringBuilder sb = new SpannableStringBuilder("ou tape dans Safari :  ");
            int start = sb.length();
            sb.append("salon.local:").append(String.valueOf(SalonService.HTTP_PORT));
            sb.setSpan(new ForegroundColorSpan(GOLD), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            url.setText(sb);
            direct.setText("Adresse directe : " + link);
            if (!link.equals(shownUrl)) {
                Bitmap b = qrBitmap(link, dp(250));
                if (b != null) qr.setImageBitmap(b);
                shownUrl = link;
            }
        }
        if (s == null) {
            setStatus(T2, "Démarrage…");
            return;
        }
        if (!s.problem.isEmpty()) {
            setStatus(RED, s.problem);
            return;
        }
        AtvRemote r = s.remote;
        if (r == null) {
            setStatus(T2, "Démarrage…");
        } else if (r.needsPairing()) {
            setStatus(GOLD, "À associer depuis l'iPhone");
        } else if (r.isReady()) {
            setStatus(GREEN, "iPhone connecté");
        } else {
            setStatus(GREEN, "Associée · prête");
        }
    }

    private void setStatus(int color, String msg) {
        SpannableStringBuilder sb = new SpannableStringBuilder("●  ");
        sb.setSpan(new ForegroundColorSpan(color), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.append(msg);
        status.setText(sb);
    }

    private View step(String n, String label) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        TextView num = text(n, 16, GOLD, sansBold);
        num.setGravity(Gravity.CENTER);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(SURFACE);
        ring.setStroke(dp(1), 0x66C9A45C);
        num.setBackground(ring);
        l.addView(num, new LinearLayout.LayoutParams(dp(30), dp(30)));
        TextView t = text(label, 20, T1, sans);
        t.setPadding(dp(14), 0, 0, 0);
        l.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return l;
    }

    private TextView text(String s, float sp, int color, Typeface tf) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(tf);
        t.setIncludeFontPadding(false);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private Typeface font(String asset, Typeface fallback) {
        try {
            return Typeface.createFromAsset(getAssets(), asset);
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static Bitmap qrBitmap(String text, int size) {
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.MARGIN, 0);
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints);
            int w = m.getWidth(), h = m.getHeight();
            int[] px = new int[w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) px[y * w + x] = m.get(x, y) ? 0xFF1A0B12 : 0xFFFFFFFF;
            }
            return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            return null;
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
