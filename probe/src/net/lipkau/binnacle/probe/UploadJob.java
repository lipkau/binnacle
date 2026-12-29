package net.lipkau.binnacle.probe;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

/**
 * Lets Android start {@link Uploader} as soon as a connection with internet is there, and keeps the app running while it
 * works. docs/adr/0002-uploads-by-themselves.md says why this is a job. It uses the connection the unit has and never
 * asks for another one.
 */
public final class UploadJob extends JobService {
    static final int ID = 1;
    /** Android doubles this after every failure, up to 5 hours. */
    private static final long BACKOFF_MS = 2 * 60_000;

    private Uploader.Holder holder;

    /** Replaces the job that is waiting, if any. A restart of the unit drops the job; {@link BootReceiver} makes a new one. */
    static void submit(Context c, long latencyMs) {
        NetworkRequest internet = new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                .build();
        JobInfo.Builder job = new JobInfo.Builder(ID, new ComponentName(c, UploadJob.class))
                .setRequiredNetwork(internet)
                .setBackoffCriteria(BACKOFF_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL);
        if (latencyMs > 0) job.setMinimumLatency(latencyMs);
        if (c.getSystemService(JobScheduler.class).schedule(job.build()) != JobScheduler.RESULT_SUCCESS) {
            Report.event("UPLOAD", "Android did not take the upload job");
        }
    }

    static boolean waiting(Context c) {
        return c.getSystemService(JobScheduler.class).getPendingJob(ID) != null;
    }

    static void cancel(Context c) {
        c.getSystemService(JobScheduler.class).cancel(ID);
    }

    static boolean online(Context c) {
        ConnectivityManager networks = c.getSystemService(ConnectivityManager.class);
        NetworkCapabilities n = networks.getNetworkCapabilities(networks.getActiveNetwork());
        return n != null && n.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && n.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        holder = again -> jobFinished(params, again);
        return Uploader.hold(this, holder);
    }

    /** The connection is gone, or Android ended the job, for example because it ran too long. True runs it again. */
    @Override
    public boolean onStopJob(JobParameters params) {
        return Uploader.release(this, holder);
    }
}
