using System.Runtime.InteropServices;
using Microsoft.Win32;

namespace FlexOdbcTrino.OdbcIt;

/// <summary>
/// ODBC-level integration test tool for flex-odbc-trino.
///
/// Drives the Windows ODBC Driver Manager (odbc32.dll) with a per-user DSN
/// in HKCU. The DSN's Driver value points at the flex-odbc host DLL (the
/// debug/test-trust-roots build from the dev bundle, or the installed DLL);
/// the host reads its launch-mode configuration from an isolated HKCU root
/// via FLEX_ODBC_ODBCINST_ROOT, so no HKLM write or MSI install is needed.
/// Captures SQLGetInfo, SQLGetTypeInfo, SQLDescribeCol, SQLColAttribute,
/// SQLGetData, SQLTables, and SQLColumns through the Driver Manager.
/// </summary>
internal static class Program
{
    private const string InstalledDll = @"C:\Program Files\flex-odbc\flex_odbc.dll";
    private const string HostConfigKey = "flex-odbc";
    private const string DsnKeyRoot = @"SOFTWARE\ODBC\ODBC.INI";
    private const string OdbcInstKeyRoot = @"SOFTWARE\ODBC\ODBCINST.INI";
    // Host 0.1.1 resolves the flex-odbc fallback key under
    // FLEX_ODBC_ODBCINST_ROOT; the tool creates it in an isolated HKCU test
    // root, so the real HKLM flex-odbc key is untouched.
    private const string DefaultDriver = "flex-odbc-trino";
    private const string DefaultDsn = "flex-odbc-trino-it";
    private const string TestRoot = @"Software\FlexOdbcTrinoIt";
    private const string DefaultRegistryRoot = TestRoot + @"\ODBC\ODBCINST.INI";

    private static int Main(string[] args)
    {
        Options options;
        try
        {
            options = Options.Parse(args);
        }
        catch (ArgumentException error)
        {
            Console.Error.WriteLine(error.Message);
            Console.Error.WriteLine(Options.Usage);
            return 2;
        }
        if (options.Help)
        {
            Console.WriteLine(Options.Usage);
            return 0;
        }
        if (!File.Exists(options.Dll))
        {
            Console.Error.WriteLine($"flex-odbc host DLL not found: {options.Dll}");
            return 2;
        }
        if (!File.Exists(options.Jar))
        {
            Console.Error.WriteLine($"sidecar jar not found: {options.Jar}");
            return 2;
        }

        ConfigureRegistry(options);
        Environment.SetEnvironmentVariable("FLEX_ODBC_ODBCINST_ROOT", options.RegistryRoot);

        var checks = new List<Check>();
        IntPtr env = IntPtr.Zero;
        IntPtr dbc = IntPtr.Zero;
        IntPtr stmt = IntPtr.Zero;
        try
        {
            if (!Connect(options, checks, out env, out dbc))
            {
                return Report(checks);
            }
            RunGetInfo(dbc, checks);
            RunGetTypeInfo(dbc, checks, ref stmt);
            RunQueryMetadata(dbc, checks, ref stmt);
            RunCatalogChecks(dbc, checks, ref stmt);
        }
        finally
        {
            if (stmt != IntPtr.Zero)
            {
                Odbc.SQLFreeHandle(Odbc.SQL_HANDLE_STMT, stmt);
            }
            if (dbc != IntPtr.Zero)
            {
                Odbc.SQLDisconnect(dbc);
                Odbc.SQLFreeHandle(Odbc.SQL_HANDLE_DBC, dbc);
            }
            if (env != IntPtr.Zero)
            {
                Odbc.SQLFreeHandle(Odbc.SQL_HANDLE_ENV, env);
            }
            CleanupRegistry(options);
        }
        return Report(checks);
    }

    private static void ConfigureRegistry(Options options)
    {
        string hostDll = Path.GetFullPath(options.Dll);
        string java = ResolveJava(options.Java);
        string jar = Path.GetFullPath(options.Jar);
        string? setupDll = ResolveSetupDll(options, hostDll);

        // Host configuration: the 0.1.1 host resolves the flex-odbc fallback
        // key under FLEX_ODBC_ODBCINST_ROOT.
        using (RegistryKey hostKey = Registry.CurrentUser.CreateSubKey(
            options.RegistryRoot + "\\" + HostConfigKey, writable: true)
            ?? throw new InvalidOperationException("could not create HKCU host config key"))
        {
            hostKey.SetValue("ProtocolType", "protobuf", RegistryValueKind.String);
            hostKey.SetValue("SidecarLaunchExecutable", java, RegistryValueKind.String);
            hostKey.SetValue("SidecarLaunchArgs", $"-jar \"{jar}\"", RegistryValueKind.String);
            hostKey.SetValue("SidecarLaunchTimeoutMs", "30000", RegistryValueKind.String);
            hostKey.SetValue("SidecarIdleTimeoutMs", "300000", RegistryValueKind.String);
            hostKey.SetValue("TransportMaxCallMs", "3600000", RegistryValueKind.String);
            hostKey.SetValue("SqlDialect", "ansi", RegistryValueKind.String);
        }

        // Per-user DSN. The Driver value is the full host DLL path so the
        // Driver Manager loads that DLL without an HKLM driver registration.
        using (RegistryKey dsnKey = Registry.CurrentUser.CreateSubKey(
            DsnKeyRoot + "\\" + options.Dsn, writable: true)
            ?? throw new InvalidOperationException("could not create HKCU DSN key"))
        {
            dsnKey.SetValue("Driver", hostDll, RegistryValueKind.String);
            dsnKey.SetValue("Server", options.Host, RegistryValueKind.String);
            dsnKey.SetValue("Port", options.Port.ToString(), RegistryValueKind.String);
            dsnKey.SetValue("Catalog", options.Catalog, RegistryValueKind.String);
            dsnKey.SetValue("Schema", options.Schema, RegistryValueKind.String);
            dsnKey.SetValue("UID", options.User, RegistryValueKind.String);
            if (!string.IsNullOrWhiteSpace(options.DsnKeyFile))
            {
                foreach (string line in File.ReadAllLines(options.DsnKeyFile))
                {
                    string trimmed = line.Trim();
                    if (trimmed.Length == 0 || trimmed.StartsWith("#", StringComparison.Ordinal))
                    {
                        continue;
                    }
                    int equals = trimmed.IndexOf('=');
                    if (equals <= 0)
                    {
                        throw new ArgumentException(
                            $"invalid line in {options.DsnKeyFile}: {trimmed}");
                    }
                    dsnKey.SetValue(
                        trimmed[..equals].Trim(),
                        trimmed[(equals + 1)..].Trim(),
                        RegistryValueKind.String);
                }
            }
        }
        using (RegistryKey sources = Registry.CurrentUser.CreateSubKey(
            DsnKeyRoot + "\\ODBC Data Sources", writable: true)
            ?? throw new InvalidOperationException("could not create HKCU ODBC Data Sources key"))
        {
            sources.SetValue(options.Dsn, options.Driver, RegistryValueKind.String);
        }

        // Per-user driver registration for completeness; the DSN's Driver
        // path is what the Driver Manager actually loads.
        using (RegistryKey driverKey = Registry.CurrentUser.CreateSubKey(
            OdbcInstKeyRoot + "\\" + options.Driver, writable: true)
            ?? throw new InvalidOperationException("could not create HKCU driver key"))
        {
            driverKey.SetValue("Driver", hostDll, RegistryValueKind.String);
            if (setupDll != null)
            {
                driverKey.SetValue("Setup", setupDll, RegistryValueKind.String);
            }
        }
        using (RegistryKey drivers = Registry.CurrentUser.CreateSubKey(
            OdbcInstKeyRoot + "\\ODBC Drivers", writable: true)
            ?? throw new InvalidOperationException("could not create HKCU ODBC Drivers key"))
        {
            drivers.SetValue(options.Driver, "Installed", RegistryValueKind.String);
        }
    }

    private static string? ResolveSetupDll(Options options, string hostDll)
    {
        if (!string.IsNullOrWhiteSpace(options.SetupDll))
        {
            return File.Exists(options.SetupDll) ? Path.GetFullPath(options.SetupDll) : null;
        }
        string directory = Path.GetDirectoryName(hostDll) ?? "";
        foreach (string name in new[] {"flex_odbc_setup.dll", "flex_odbc_setup_debug.dll"})
        {
            string candidate = Path.Combine(directory, name);
            if (File.Exists(candidate))
            {
                return candidate;
            }
        }
        return null;
    }

    private static void CleanupRegistry(Options options)
    {
        if (options.KeepRegistry)
        {
            return;
        }
        try
        {
            Registry.CurrentUser.DeleteSubKeyTree(TestRoot, throwOnMissingSubKey: false);
            Registry.CurrentUser.DeleteSubKeyTree(
                DsnKeyRoot + "\\" + options.Dsn, throwOnMissingSubKey: false);
            using (RegistryKey? sources = Registry.CurrentUser.OpenSubKey(
                DsnKeyRoot + "\\ODBC Data Sources", writable: true))
            {
                sources?.DeleteValue(options.Dsn, throwOnMissingValue: false);
            }
            Registry.CurrentUser.DeleteSubKeyTree(
                OdbcInstKeyRoot + "\\" + options.Driver, throwOnMissingSubKey: false);
            using (RegistryKey? drivers = Registry.CurrentUser.OpenSubKey(
                OdbcInstKeyRoot + "\\ODBC Drivers", writable: true))
            {
                drivers?.DeleteValue(options.Driver, throwOnMissingValue: false);
            }
        }
        catch (Exception error)
        {
            Console.Error.WriteLine($"could not remove test registry keys: {error.Message}");
        }
    }

    private static string ResolveJava(string java)
    {
        if (Path.IsPathRooted(java))
        {
            return java;
        }
        string fileName = java.EndsWith(".exe", StringComparison.OrdinalIgnoreCase)
            ? java
            : java + ".exe";
        string? path = Environment.GetEnvironmentVariable("PATH");
        if (path != null)
        {
            foreach (string directory in path.Split(Path.PathSeparator))
            {
                if (directory.Length == 0)
                {
                    continue;
                }
                string candidate = Path.Combine(directory, fileName);
                if (File.Exists(candidate))
                {
                    return Path.GetFullPath(candidate);
                }
            }
        }
        return java;
    }

    private static bool Connect(Options options, List<Check> checks, out IntPtr env, out IntPtr dbc)
    {
        env = IntPtr.Zero;
        dbc = IntPtr.Zero;
        short rc = Odbc.SQLAllocHandle(Odbc.SQL_HANDLE_ENV, IntPtr.Zero, out env);
        if (!Ok(rc))
        {
            checks.Add(new Check("odbc.alloc_env", false, $"rc={rc}"));
            return false;
        }
        rc = Odbc.SQLSetEnvAttr(env, Odbc.SQL_ATTR_ODBC_VERSION, (IntPtr)Odbc.SQL_OV_ODBC3, 0);
        if (!Ok(rc))
        {
            checks.Add(new Check("odbc.set_env_attr", false, $"rc={rc}"));
            return false;
        }
        rc = Odbc.SQLAllocHandle(Odbc.SQL_HANDLE_DBC, env, out dbc);
        if (!Ok(rc))
        {
            checks.Add(new Check("odbc.alloc_dbc", false, $"rc={rc}"));
            return false;
        }
        string connectionString = $"DSN={options.Dsn};";
        char[] outString = new char[1024];
        rc = Odbc.SQLDriverConnectW(
            dbc, IntPtr.Zero, connectionString, Odbc.SQL_NTS,
            outString, (short)outString.Length, out short outLen, Odbc.SQL_DRIVER_NOPROMPT);
        bool connected = Ok(rc);
        checks.Add(new Check(
            "odbc.connect", connected,
            connected ? "" : $"rc={rc} {Diagnostics("DBC", Odbc.SQL_HANDLE_DBC, dbc)}"));
        if (!connected)
        {
            return false;
        }
        Console.WriteLine($"Connected: {new string(outString, 0, Math.Min((int)outLen, outString.Length))}");
        return true;
    }

    private static void RunGetInfo(IntPtr dbc, List<Check> checks)
    {
        Console.WriteLine();
        Console.WriteLine("== SQLGetInfo ==");
        var strings = new (ushort Type, string Name)[]
        {
            (17, "SQL_DBMS_NAME"),
            (18, "SQL_DBMS_VER"),
            (6, "SQL_DRIVER_NAME"),
            (7, "SQL_DRIVER_VER"),
            (29, "SQL_IDENTIFIER_QUOTE_CHAR"),
            (10003, "SQL_CATALOG_NAME"),
            (41, "SQL_CATALOG_NAME_SEPARATOR"),
            (42, "SQL_CATALOG_TERM"),
            (39, "SQL_SCHEMA_TERM"),
            (45, "SQL_TABLE_TERM"),
        };
        foreach (var (type, name) in strings)
        {
            Console.WriteLine($"  {name,-28} = {GetInfoString(dbc, type)}");
        }
        Console.WriteLine($"  {"SQL_TXN_CAPABLE",-28} = {GetInfoNumber(dbc, 46, 2)}");
        Console.WriteLine($"  {"SQL_SCROLL_OPTIONS",-28} = 0x{GetInfoNumber(dbc, 44, 4):X}");
        Console.WriteLine($"  {"SQL_GETDATA_EXTENSIONS",-28} = 0x{GetInfoNumber(dbc, 81, 4):X}");
        string dbms = GetInfoString(dbc, 17);
        checks.Add(new Check("odbc.get_info", dbms == "Trino", $"SQL_DBMS_NAME={dbms}"));
    }

    private static void RunGetTypeInfo(IntPtr dbc, List<Check> checks, ref IntPtr stmt)
    {
        Console.WriteLine();
        Console.WriteLine("== SQLGetTypeInfo(SQL_ALL_TYPES) ==");
        short rc = AllocStmt(dbc, ref stmt);
        if (!Ok(rc))
        {
            checks.Add(new Check("odbc.get_type_info", false, $"alloc stmt rc={rc}"));
            return;
        }
        rc = Odbc.SQLGetTypeInfoW(stmt, Odbc.SQL_ALL_TYPES);
        if (!Ok(rc))
        {
            checks.Add(new Check(
                "odbc.get_type_info", false,
                $"rc={rc} {Diagnostics("STMT", Odbc.SQL_HANDLE_STMT, stmt)}"));
            return;
        }
        Console.WriteLine(
            $"  {"TYPE_NAME",-24} {"DATA_TYPE",9} {"SIZE",6} {"DIGITS",6} {"NULL",4} "
            + $"{"SEARCH",6} {"UNSIGNED",8} {"LOCAL_TYPE_NAME",-24} {"MIN_S",5} {"MAX_S",5} {"RADIX",5}");
        int rows = 0;
        while (true)
        {
            short fetch = Odbc.SQLFetch(stmt);
            if (fetch == Odbc.SQL_NO_DATA)
            {
                break;
            }
            if (!Ok(fetch))
            {
                checks.Add(new Check(
                    "odbc.get_type_info", false,
                    $"fetch rc={fetch} {Diagnostics("STMT", Odbc.SQL_HANDLE_STMT, stmt)}"));
                return;
            }
            rows++;
            Console.WriteLine(
                $"  {GetDataString(stmt, 1),-24} {GetDataString(stmt, 2),9} {GetDataString(stmt, 3),6} "
                + $"{GetDataString(stmt, 9),6} {GetDataString(stmt, 11),4} {GetDataString(stmt, 13),6} "
                + $"{GetDataString(stmt, 14),8} {GetDataString(stmt, 15),-24} {GetDataString(stmt, 16),5} "
                + $"{GetDataString(stmt, 17),5} {GetDataString(stmt, 19),5}");
        }
        checks.Add(new Check("odbc.get_type_info", rows > 0, $"rows={rows}"));
        Odbc.SQLFreeHandle(Odbc.SQL_HANDLE_STMT, stmt);
        stmt = IntPtr.Zero;
    }

    private static void RunQueryMetadata(IntPtr dbc, List<Check> checks, ref IntPtr stmt)
    {
        Console.WriteLine();
        Console.WriteLine("== SQLDescribeCol / SQLColAttribute / SQLGetData ==");
        short rc = AllocStmt(dbc, ref stmt);
        if (!Ok(rc))
        {
            checks.Add(new Check("odbc.query_metadata", false, $"alloc stmt rc={rc}"));
            return;
        }
        string sql =
            "SELECT CAST(1 AS TINYINT) AS ti, CAST(2 AS SMALLINT) AS si, "
            + "CAST(3 AS INTEGER) AS i, CAST(4 AS BIGINT) AS bi, "
            + "CAST(1.5 AS REAL) AS r, CAST(2.5 AS DOUBLE) AS d, "
            + "CAST(12345678901234567890.1234567890 AS DECIMAL(38,10)) AS dec, "
            + "'text' AS v, from_hex('0102') AS bin, "
            + "DATE '2024-01-02' AS dt, TIME '12:34:56.789' AS tm, "
            + "TIMESTAMP '2024-01-02 03:04:05.123456' AS ts, "
            + "TIME '12:00:00 +02:00' AS tmz, "
            + "TIMESTAMP '2024-01-01 12:00:00 +02:00' AS tsz, "
            + "UUID '12151fd2-7586-11e9-8f9e-2a86e4085a59' AS u, "
            + "JSON '{\"a\":1}' AS j, ARRAY[1,2,3] AS arr, "
            + "MAP(ARRAY['a'], ARRAY[1]) AS m, ROW(1, 'x') AS rw";
        rc = Odbc.SQLExecDirectW(stmt, sql, Odbc.SQL_NTS);
        if (!Ok(rc))
        {
            checks.Add(new Check(
                "odbc.exec_direct", false,
                $"rc={rc} {Diagnostics("STMT", Odbc.SQL_HANDLE_STMT, stmt)}"));
            return;
        }
        checks.Add(new Check("odbc.exec_direct", true, ""));
        rc = Odbc.SQLNumResultCols(stmt, out short columnCount);
        if (!Ok(rc))
        {
            checks.Add(new Check("odbc.num_result_cols", false, $"rc={rc}"));
            return;
        }
        Console.WriteLine($"  columns={columnCount}");
        for (short col = 1; col <= columnCount; col++)
        {
            char[] name = new char[256];
            short describe = Odbc.SQLDescribeColW(
                stmt, col, name, (short)name.Length, out short nameLen,
                out short dataType, out UIntPtr columnSize, out short decimalDigits,
                out short nullable);
            string columnName = new string(name, 0, Math.Min((int)nameLen, name.Length));
            if (!Ok(describe))
            {
                Console.WriteLine($"  col {col}: SQLDescribeColW rc={describe}");
                continue;
            }
            Console.WriteLine(
                $"  col {col,2} {columnName,-6} type={dataType,4} size={columnSize,6} "
                + $"digits={decimalDigits,2} nullable={nullable} "
                + $"typeName=\"{ColAttrString(stmt, col, 14)}\" "
                + $"localTypeName=\"{ColAttrString(stmt, col, 29)}\" "
                + $"baseTable=\"{ColAttrString(stmt, col, 23)}\" "
                + $"baseColumn=\"{ColAttrString(stmt, col, 22)}\" "
                + $"updatable={ColAttrNumber(stmt, col, 10)} "
                + $"searchable={ColAttrNumber(stmt, col, 13)} "
                + $"caseSensitive={ColAttrNumber(stmt, col, 12)} "
                + $"unsigned={ColAttrNumber(stmt, col, 8)} "
                + $"radix={ColAttrNumber(stmt, col, 32)} "
                + $"fixedPrecScale={ColAttrNumber(stmt, col, 9)} "
                + $"autoUnique={ColAttrNumber(stmt, col, 11)}");
        }
        checks.Add(new Check("odbc.describe_columns", columnCount == 19, $"columns={columnCount}"));

        short fetch = Odbc.SQLFetch(stmt);
        if (!Ok(fetch))
        {
            checks.Add(new Check(
                "odbc.fetch", false,
                $"rc={fetch} {Diagnostics("STMT", Odbc.SQL_HANDLE_STMT, stmt)}"));
            return;
        }
        checks.Add(new Check("odbc.fetch", true, ""));
        Console.WriteLine("  row 1 values (SQLGetData SQL_C_WCHAR):");
        for (short col = 1; col <= columnCount; col++)
        {
            var (dataRc, value, indicator) = ReadDataString(stmt, col);
            string shown = indicator == -1 ? "<NULL>" : value ?? "";
            Console.WriteLine(
                $"    col {col,2}: rc={dataRc,2} len={indicator,4} value=\"{shown}\"");
        }
        checks.Add(new Check("odbc.get_data", true, ""));
        Odbc.SQLFreeHandle(Odbc.SQL_HANDLE_STMT, stmt);
        stmt = IntPtr.Zero;
    }

    private static void RunCatalogChecks(IntPtr dbc, List<Check> checks, ref IntPtr stmt)
    {
        Console.WriteLine();
        Console.WriteLine("== SQLTables / SQLColumns ==");
        short rc = AllocStmt(dbc, ref stmt);
        if (!Ok(rc))
        {
            checks.Add(new Check("odbc.catalog", false, $"alloc stmt rc={rc}"));
            return;
        }
        rc = Odbc.SQLTablesW(stmt, null, 0, null, 0, null, 0, null, 0);
        if (!Ok(rc))
        {
            Console.WriteLine(
                $"  SQLTablesW rc={rc} {Diagnostics("STMT", Odbc.SQL_HANDLE_STMT, stmt)}");
            checks.Add(new Check("odbc.tables", false, $"rc={rc}"));
        }
        else
        {
            int rows = 0;
            while (Odbc.SQLFetch(stmt) != Odbc.SQL_NO_DATA)
            {
                rows++;
                if (rows <= 10)
                {
                    Console.WriteLine(
                        $"  table: {GetDataString(stmt, 1)}.{GetDataString(stmt, 2)}."
                        + $"{GetDataString(stmt, 3)} type={GetDataString(stmt, 4)}");
                }
            }
            Console.WriteLine($"  SQLTablesW rows={rows}");
            checks.Add(new Check("odbc.tables", true, $"rows={rows}"));
        }
        Odbc.SQLFreeHandle(Odbc.SQL_HANDLE_STMT, stmt);
        stmt = IntPtr.Zero;

        rc = AllocStmt(dbc, ref stmt);
        if (!Ok(rc))
        {
            return;
        }
        rc = Odbc.SQLColumnsW(stmt, null, 0, null, 0, "flex_odbc_it_tool", Odbc.SQL_NTS, null, 0);
        if (!Ok(rc))
        {
            Console.WriteLine(
                $"  SQLColumnsW rc={rc} {Diagnostics("STMT", Odbc.SQL_HANDLE_STMT, stmt)}");
            checks.Add(new Check("odbc.columns", false, $"rc={rc}"));
        }
        else
        {
            int rows = 0;
            while (Odbc.SQLFetch(stmt) != Odbc.SQL_NO_DATA)
            {
                rows++;
                if (rows <= 10)
                {
                    Console.WriteLine(
                        $"  column: {GetDataString(stmt, 3)}.{GetDataString(stmt, 4)} "
                        + $"type={GetDataString(stmt, 5)} typeName={GetDataString(stmt, 6)} "
                        + $"size={GetDataString(stmt, 7)} digits={GetDataString(stmt, 9)}");
                }
            }
            Console.WriteLine($"  SQLColumnsW rows={rows}");
            checks.Add(new Check("odbc.columns", true, $"rows={rows}"));
        }
        Odbc.SQLFreeHandle(Odbc.SQL_HANDLE_STMT, stmt);
        stmt = IntPtr.Zero;
    }

    private static short AllocStmt(IntPtr dbc, ref IntPtr stmt)
    {
        short rc = Odbc.SQLAllocHandle(Odbc.SQL_HANDLE_STMT, dbc, out stmt);
        return rc;
    }

    private static bool Ok(short rc) => rc == Odbc.SQL_SUCCESS || rc == Odbc.SQL_SUCCESS_WITH_INFO;

    private static string GetInfoString(IntPtr dbc, ushort infoType)
    {
        int bytes = 1024 * 2;
        IntPtr buffer = Marshal.AllocHGlobal(bytes);
        try
        {
            short rc = Odbc.SQLGetInfoW(dbc, infoType, buffer, (short)bytes, out _);
            if (!Ok(rc))
            {
                return $"<rc={rc}>";
            }
            return Marshal.PtrToStringUni(buffer) ?? "";
        }
        finally
        {
            Marshal.FreeHGlobal(buffer);
        }
    }

    private static long GetInfoNumber(IntPtr dbc, ushort infoType, int width)
    {
        IntPtr buffer = Marshal.AllocHGlobal(8);
        try
        {
            Marshal.WriteInt64(buffer, 0);
            short rc = Odbc.SQLGetInfoW(dbc, infoType, buffer, (short)width, out _);
            if (!Ok(rc))
            {
                return -9999;
            }
            return width switch
            {
                2 => Marshal.ReadInt16(buffer),
                4 => Marshal.ReadInt32(buffer),
                _ => Marshal.ReadInt64(buffer),
            };
        }
        finally
        {
            Marshal.FreeHGlobal(buffer);
        }
    }

    private static string ColAttrString(IntPtr stmt, short col, ushort field)
    {
        int chars = 512;
        IntPtr buffer = Marshal.AllocHGlobal(chars * 2);
        try
        {
            short rc = Odbc.SQLColAttributeW(
                stmt, col, field, buffer, (short)(chars * 2), out _, out _);
            if (!Ok(rc))
            {
                return $"<rc={rc}>";
            }
            return Marshal.PtrToStringUni(buffer) ?? "";
        }
        finally
        {
            Marshal.FreeHGlobal(buffer);
        }
    }

    private static long ColAttrNumber(IntPtr stmt, short col, ushort field)
    {
        short rc = Odbc.SQLColAttributeW(
            stmt, col, field, IntPtr.Zero, 0, out _, out IntPtr number);
        return Ok(rc) ? number.ToInt64() : -9999;
    }

    private static (short Rc, string? Value, long Indicator) ReadDataString(IntPtr stmt, short col)
    {
        int chars = 4096;
        IntPtr buffer = Marshal.AllocHGlobal(chars * 2);
        try
        {
            short rc = Odbc.SQLGetData(
                stmt, col, Odbc.SQL_C_WCHAR, buffer, (IntPtr)(chars * 2), out IntPtr indicator);
            long length = indicator.ToInt64();
            if (length == -1)
            {
                return (rc, null, length);
            }
            return (rc, Marshal.PtrToStringUni(buffer) ?? "", length);
        }
        finally
        {
            Marshal.FreeHGlobal(buffer);
        }
    }

    private static string GetDataString(IntPtr stmt, short col)
    {
        var (_, value, indicator) = ReadDataString(stmt, col);
        return indicator == -1 ? "<NULL>" : value ?? "";
    }

    private static string Diagnostics(string label, short handleType, IntPtr handle)
    {
        var parts = new List<string>();
        for (short rec = 1; rec <= 16; rec++)
        {
            char[] state = new char[6];
            char[] message = new char[1024];
            short rc = Odbc.SQLGetDiagRecW(
                handleType, handle, rec, state, out int native, message,
                (short)message.Length, out short textLen);
            if (!Ok(rc))
            {
                break;
            }
            string sqlState = new string(state, 0, 5);
            string text = new string(message, 0, Math.Min((int)textLen, message.Length));
            parts.Add($"[{label}] {sqlState} native={native}: {text}");
        }
        return parts.Count == 0 ? "(no diagnostics)" : string.Join(" | ", parts);
    }

    private static int Report(List<Check> checks)
    {
        Console.WriteLine();
        int failed = 0;
        foreach (Check check in checks)
        {
            if (check.Passed)
            {
                Console.WriteLine($"PASS  {check.Name}");
            }
            else
            {
                failed++;
                Console.WriteLine($"FAIL  {check.Name}: {check.Detail}");
            }
        }
        Console.WriteLine();
        Console.WriteLine($"{checks.Count - failed} passed, {failed} failed");
        return failed == 0 ? 0 : 1;
    }

    private sealed record Check(string Name, bool Passed, string Detail);

    private sealed class Options
    {
        public const string Usage =
            "usage: dotnet run --project tests/odbc-it -- [options]\n"
            + "  --dll <path>        flex-odbc host DLL loaded by the Driver Manager via the DSN\n"
            + "                      (default flex-odbc-dev\\flex_odbc.dll, then flex_odbc_test.dll,\n"
            + "                      then C:\\Program Files\\flex-odbc\\flex_odbc.dll)\n"
            + "  --setup-dll <path>  flex-odbc setup DLL for the driver key (optional)\n"
            + "  --dsn <name>        per-user DSN name (default flex-odbc-trino-it)\n"
            + "  --driver <name>     driver description (default flex-odbc-trino)\n"
            + "  --jar <path>        sidecar jar (default target\\flex-odbc-trino-sidecar.jar)\n"
            + "  --java <path>       java.exe (default java on PATH)\n"
            + "  --url <url>         Trino URL (default http://localhost:8080)\n"
            + "  --catalog <name>    catalog (default memory)\n"
            + "  --schema <name>     schema (default default)\n"
            + "  --user <name>       Trino user (default test)\n"
            + "  --dsn-key-file <p>  file of extra DSN KEY=VALUE lines (for example PWD, SSL)\n"
            + "  --registry-root <p> HKCU root for the host launch config via FLEX_ODBC_ODBCINST_ROOT\n"
            + "                      (default Software\\FlexOdbcTrinoIt\\ODBC\\ODBCINST.INI)\n"
            + "  --keep-registry     keep the HKCU test DSN and driver key\n"
            + "  --help              show this help";

        public string Dll { get; private set; } = DefaultDll();
        public string SetupDll { get; private set; } = "";
        public string Dsn { get; private set; } = DefaultDsn;
        public string Jar { get; private set; } = DefaultJar();
        public string Java { get; private set; } = "java";
        public string Url { get; private set; } = "http://localhost:8080";
        public string Catalog { get; private set; } = "memory";
        public string Schema { get; private set; } = "default";
        public string User { get; private set; } = "test";
        public string Driver { get; private set; } = DefaultDriver;
        public string RegistryRoot { get; private set; } = DefaultRegistryRoot;
        public string DsnKeyFile { get; private set; } = "";
        public bool KeepRegistry { get; private set; }
        public bool Help { get; private set; }

        public string Host => new Uri(Url).Host;
        public int Port => new Uri(Url).Port > 0 ? new Uri(Url).Port : 8080;

        private static string? ProjectRoot()
        {
            string? directory = AppContext.BaseDirectory;
            while (directory != null)
            {
                if (File.Exists(Path.Combine(directory, "pom.xml")))
                {
                    return directory;
                }
                directory = Directory.GetParent(directory)?.FullName;
            }
            return null;
        }

        private static string DefaultJar()
        {
            string? root = ProjectRoot();
            return root == null
                ? Path.Combine("target", "flex-odbc-trino-sidecar.jar")
                : Path.Combine(root, "target", "flex-odbc-trino-sidecar.jar");
        }

        private static string DefaultDll()
        {
            string? root = ProjectRoot();
            if (root != null)
            {
                string bundled = Path.Combine(root, "flex-odbc-dev", "flex_odbc.dll");
                if (File.Exists(bundled))
                {
                    return bundled;
                }
                string testDll = Path.Combine(root, "flex-odbc-dev", "flex_odbc_test.dll");
                if (File.Exists(testDll))
                {
                    return testDll;
                }
            }
            return InstalledDll;
        }

        public static Options Parse(string[] args)
        {
            var options = new Options();
            int index = 0;
            while (index < args.Length)
            {
                string flag = args[index];
                switch (flag)
                {
                    case "--help":
                    case "-h":
                        options.Help = true;
                        index++;
                        break;
                    case "--keep-registry":
                        options.KeepRegistry = true;
                        index++;
                        break;
                    case "--dll":
                    case "--setup-dll":
                    case "--dsn":
                    case "--jar":
                    case "--java":
                    case "--url":
                    case "--catalog":
                    case "--schema":
                    case "--user":
                    case "--driver":
                    case "--dsn-key-file":
                    case "--registry-root":
                        if (index + 1 >= args.Length)
                        {
                            throw new ArgumentException($"{flag} requires a value");
                        }
                        string value = args[index + 1];
                        switch (flag)
                        {
                            case "--dll": options.Dll = value; break;
                            case "--setup-dll": options.SetupDll = value; break;
                            case "--dsn": options.Dsn = value; break;
                            case "--jar": options.Jar = value; break;
                            case "--java": options.Java = value; break;
                            case "--url": options.Url = value; break;
                            case "--catalog": options.Catalog = value; break;
                            case "--schema": options.Schema = value; break;
                            case "--user": options.User = value; break;
                            case "--driver": options.Driver = value; break;
                            case "--dsn-key-file": options.DsnKeyFile = value; break;
                            case "--registry-root": options.RegistryRoot = value; break;
                        }
                        index += 2;
                        break;
                    default:
                        throw new ArgumentException($"unknown flag: {flag}");
                }
            }
            return options;
        }
    }
}

internal static class Odbc
{
    public const short SQL_HANDLE_ENV = 1;
    public const short SQL_HANDLE_DBC = 2;
    public const short SQL_HANDLE_STMT = 3;
    public const short SQL_SUCCESS = 0;
    public const short SQL_SUCCESS_WITH_INFO = 1;
    public const short SQL_NO_DATA = 100;
    public const short SQL_NTS = -3;
    public const short SQL_DRIVER_NOPROMPT = 0;
    public const int SQL_ATTR_ODBC_VERSION = 200;
    public const int SQL_OV_ODBC3 = 3;
    public const short SQL_C_WCHAR = -8;
    public const short SQL_ALL_TYPES = 0;

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall)]
    public static extern short SQLAllocHandle(
        short handleType, IntPtr inputHandle, out IntPtr outputHandle);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall)]
    public static extern short SQLFreeHandle(short handleType, IntPtr handle);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall)]
    public static extern short SQLSetEnvAttr(
        IntPtr environmentHandle, int attribute, IntPtr value, int stringLength);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall, CharSet = CharSet.Unicode)]
    public static extern short SQLDriverConnectW(
        IntPtr connectionHandle, IntPtr windowHandle,
        string inConnectionString, short inConnectionStringLength,
        [Out] char[] outConnectionString, short bufferLength,
        out short stringLength2Ptr, short driverCompletion);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall)]
    public static extern short SQLDisconnect(IntPtr connectionHandle);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall, CharSet = CharSet.Unicode)]
    public static extern short SQLExecDirectW(
        IntPtr statementHandle, string statementText, int textLength);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall)]
    public static extern short SQLNumResultCols(IntPtr statementHandle, out short columnCount);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall, CharSet = CharSet.Unicode)]
    public static extern short SQLDescribeColW(
        IntPtr statementHandle, short columnNumber,
        [Out] char[] columnName, short bufferLength, out short nameLength,
        out short dataType, out UIntPtr columnSize, out short decimalDigits,
        out short nullable);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall)]
    public static extern short SQLColAttributeW(
        IntPtr statementHandle, short columnNumber, ushort fieldIdentifier,
        IntPtr characterAttributePtr, short bufferLength,
        out short stringLengthPtr, out IntPtr numericAttributePtr);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall)]
    public static extern short SQLGetData(
        IntPtr statementHandle, short columnNumber, short targetType,
        IntPtr targetValuePtr, IntPtr bufferLength, out IntPtr strLenOrIndPtr);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall)]
    public static extern short SQLFetch(IntPtr statementHandle);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall)]
    public static extern short SQLGetTypeInfoW(IntPtr statementHandle, short dataType);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall, CharSet = CharSet.Unicode)]
    public static extern short SQLTablesW(
        IntPtr statementHandle,
        string? catalogName, short catalogNameLength,
        string? schemaName, short schemaNameLength,
        string? tableName, short tableNameLength,
        string? tableType, short tableTypeLength);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall, CharSet = CharSet.Unicode)]
    public static extern short SQLColumnsW(
        IntPtr statementHandle,
        string? catalogName, short catalogNameLength,
        string? schemaName, short schemaNameLength,
        string? tableName, short tableNameLength,
        string? columnName, short columnNameLength);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall)]
    public static extern short SQLGetInfoW(
        IntPtr connectionHandle, ushort infoType,
        IntPtr infoValuePtr, short bufferLength, out short stringLengthPtr);

    [DllImport("odbc32", CallingConvention = CallingConvention.StdCall, CharSet = CharSet.Unicode)]
    public static extern short SQLGetDiagRecW(
        short handleType, IntPtr handle, short recNumber,
        [Out] char[] sqlState, out int nativeError,
        [Out] char[] messageText, short bufferLength, out short textLengthPtr);
}
