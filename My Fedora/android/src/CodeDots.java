package dev.myfedora;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

final class CodeDots extends View {
    private final Paint fill=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private int count;
    private int columns=1;

    CodeDots(Context context){
        super(context);
        density=getResources().getDisplayMetrics().density;
        fill.setColor(0xffad59fa);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setCount(int value){
        count=value;
        requestLayout();
        invalidate();
    }

    @Override protected void onMeasure(int widthSpec,int heightSpec){
        int width=MeasureSpec.getSize(widthSpec);
        columns=Math.max(1,(int)(width/(20*density)));
        int rows=count==0?1:(count-1)/columns+1;
        int height=Math.round((18+rows*20f)*density);
        setMeasuredDimension(width,resolveSize(height,heightSpec));
    }

    @Override protected void onDraw(Canvas canvas){
        float spacing=20*density;
        for(int start=0,row=0;start<count;start+=columns,row++){
            int length=Math.min(columns,count-start);
            float x=(getWidth()-(length-1)*spacing)/2;
            float y=(18+row*20)*density;
            for(int digit=0;digit<length;digit++){
                canvas.drawCircle(x+digit*spacing,y,5.5f*density,fill);
            }
        }
    }
}
