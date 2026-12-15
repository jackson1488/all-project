package dev.myfedora;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.Drawable;

final class Fingerprint extends Drawable {
    private final Drawable background;
    private final Paint stroke=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    Fingerprint(Context context,Drawable background){
        this.background=background;
        density=context.getResources().getDisplayMetrics().density;
        stroke.setColor(0xffdec6ff);stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.5f);stroke.setStrokeCap(Paint.Cap.ROUND);
    }
    @Override public void draw(Canvas canvas){
        background.setBounds(getBounds());background.draw(canvas);
        canvas.save();canvas.translate(getBounds().exactCenterX()-14*density,getBounds().exactCenterY()-14*density);
        canvas.scale(density,density);
        canvas.drawArc(3,3,25,26,185,166,false,stroke);
        canvas.drawArc(6,6,22,23,161,215,false,stroke);
        canvas.drawArc(9,9,19,19,164,221,false,stroke);
        Path line=new Path();line.moveTo(14,12);line.cubicTo(17,12,15,21,12,25);
        line.moveTo(20,16);line.quadTo(21,22,17,26);canvas.drawPath(line,stroke);
        canvas.restore();
    }
    @Override public void setAlpha(int alpha){stroke.setAlpha(alpha);invalidateSelf();}
    @Override public void setColorFilter(ColorFilter filter){stroke.setColorFilter(filter);invalidateSelf();}
    @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
