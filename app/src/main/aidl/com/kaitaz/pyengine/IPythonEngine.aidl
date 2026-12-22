package com.kaitaz.pyengine;

import android.os.ParcelFileDescriptor;

interface IPythonEngine {
    /** Eksekusi standar untuk skrip & lampiran < 500 KB. Mengembalikan JSON hasil. */
    String runPython(String execId, String code, String attachmentsJson, long timeoutMs);

    /** Eksekusi dengan file lampiran besar (CSV/XLSX/PDF) via ParcelFileDescriptor. */
    String runPythonWithFile(String execId, String code, String fileName, in ParcelFileDescriptor inputFd, long timeoutMs);

    /** Batalkan eksekusi yang sedang berjalan berdasarkan execId. */
    boolean cancelExecution(String execId);

    /** Metadata runtime: versi CPython, ABI, daftar paket inti + paket user. */
    String getEngineInfo();
}
