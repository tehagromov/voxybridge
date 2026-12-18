package com.gtnewhorizons.voxyangelica.common.world.service;

import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.thread.Service;
import com.gtnewhorizons.voxyangelica.common.thread.ServiceManager;
import com.gtnewhorizons.voxyangelica.common.world.WorldEngine;
import com.gtnewhorizons.voxyangelica.common.world.WorldSection;

import java.util.concurrent.ConcurrentLinkedDeque;

public class SectionSavingService {
    private static final int SOFT_MAX_QUEUE_SIZE = 5_000;

    private final Service service;
    private static final class SaveEntry {
        final WorldEngine engine;
        final WorldSection section;

        SaveEntry(WorldEngine engine, WorldSection section) {
            this.engine = engine;
            this.section = section;
        }
    }

    private final ConcurrentLinkedDeque<SaveEntry> saveQueue = new ConcurrentLinkedDeque<>();

    public SectionSavingService(ServiceManager sm) {
        this.service = sm.createServiceNoCleanup(this::processJob, 100, "Section saving service");
    }

    private Runnable processJob() {
        return () -> {
            SaveEntry task = this.saveQueue.pop();
            WorldSection section = task.section;
            section.assertNotFree();
            try {
                //Unmark it dirty here so that it doesnt pointlessly resave
                if (section.exchangeIsInSaveQueue(false)) {
                    section.setNotDirty();
                    task.engine.storage.saveSection(section);
                } else {
                    section.setNotDirty();
                }
            } catch (Exception e) {
                Logger.error("Voxy saver had an exception while executing please check logs and report error", e);
            }
            section.release();
        };
    }

    public boolean enqueueSave(WorldEngine in, WorldSection section, boolean nonBlocking, boolean sectionAlreadyAcquired) {
        //If its not enqueued for saving then enqueue it
        if (section.exchangeIsInSaveQueue(true)) {
            if (!sectionAlreadyAcquired) {
                section.acquire(); //Acquire the section for use
            }

            //Hard limit the save count to prevent OOM
            if ((!nonBlocking) && this.getTaskCount() > SOFT_MAX_QUEUE_SIZE) {
                Thread.yield();
                //If we are still full, process entries in the queue ourselves instead of waiting for the service
                while (this.getTaskCount() > SOFT_MAX_QUEUE_SIZE && this.service.isLive()) {
                    if (!this.service.steal()) {
                        break;
                    }
                    this.processJob().run();
                }
            }

            this.saveQueue.add(new SaveEntry(in, section));
            this.service.execute();
            return true;
        }
        return false;
    }

    public void shutdown() {
        if (this.service.numJobs() != 0) {
            Logger.error("Voxy section saving still in progress, estimated " + this.service.numJobs() + " sections remaining.");
            this.service.blockTillEmpty();
        }
        this.service.shutdown();
        //Manually save any remaining entries
        while (!this.saveQueue.isEmpty()) {
            this.processJob().run();
        }
    }

    public int getTaskCount() {
        return this.service.numJobs();
    }
}