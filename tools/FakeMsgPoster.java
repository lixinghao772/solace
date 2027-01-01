import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;

public class FakeMsgPoster {
    public static void main(String[] args) {
        String sender = args.length > 0 ? args[0] : "大号本号";
        String msg = args.length > 1 ? args[1] : "在干嘛呢，晚上出来吃饭不？";
        try {
            android.os.Looper.prepare();
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Object at = atCls.getMethod("systemMain").invoke(null);
            Context sysCtx = (Context) atCls.getMethod("getSystemContext").invoke(at);
            Context ctx = sysCtx.createPackageContext("com.android.shell", 0);

            String ch = "fake_msg_ch";
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(ch, "fake external msg", NotificationManager.IMPORTANCE_HIGH));

            RemoteInput ri = new RemoteInput.Builder("fake_msg_reply_key").setLabel("回复").build();
            Intent replyIntent = new Intent("com.yuwen.app.reply.ACTION_SELF_TEST_ACK");
            replyIntent.setClassName("com.yuwen.warm.debug", "com.yuwen.app.reply.ReplyActionReceiver");
            PendingIntent pi = PendingIntent.getBroadcast(
                ctx, (int)(System.currentTimeMillis() % 100000),
                replyIntent, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

            Intent openIntent = new Intent(Intent.ACTION_MAIN);
            openIntent.setClassName("com.yuwen.warm.debug", "com.yuwen.app.MainActivity");
            PendingIntent contentPi = PendingIntent.getActivity(ctx, 1, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification n = new Notification.Builder(ctx, ch)
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle(sender)
                .setContentText(msg)
                .setContentIntent(contentPi)
                .addAction(new Notification.Action.Builder(null, "直接回复", pi).addRemoteInput(ri).build())
                .build();
            int id = (int)(System.currentTimeMillis() % 1000000);
            nm.notify(id, n);
            System.out.println("POSTED id=" + id + " pkg=" + ctx.getPackageName() + " from=" + sender + " text=" + msg);
        } catch (Throwable t) {
            t.printStackTrace();
            System.exit(1);
        }
    }
}
