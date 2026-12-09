/*
 * Copyright (C) 2024 The LibreMobileOS Foundation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.server.display;

import android.content.Context;
import android.hardware.display.DisplayManagerInternal;
import android.util.Slog;

import com.android.server.LocalServices;
import com.android.server.SystemService;
import com.libremobileos.freeform.server.LMOFreeformService;
import com.libremobileos.freeform.server.LMOFreeformServiceHolder;
import com.libremobileos.freeform.server.LMOFreeformUIService;

public class FreeformService extends SystemService {
    private static final String TAG = "FreeformService";

    public FreeformService(Context context) {
        super(context);
    }

    @Override
    public void onStart() {
        Slog.i(TAG, "Starting FreeformService");
    }

    @Override
    public void onBootPhase(int phase) {
        if (phase == PHASE_SYSTEM_SERVICES_READY) {
            DisplayManagerInternal displayManager =
                    LocalServices.getService(DisplayManagerInternal.class);
            if (displayManager == null) {
                Slog.e(TAG, "DisplayManagerInternal is null, skipping LMO Freeform init");
                return;
            }
            LMOFreeformService freeformService = new LMOFreeformService(displayManager);
            LMOFreeformUIService uiService =
                    new LMOFreeformUIService(getContext(), displayManager, freeformService);
            LMOFreeformServiceHolder.init(uiService, freeformService);
        }
    }
}
