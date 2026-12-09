using System.Text;

namespace Waypoint.Core.Sync.Net;

/// <summary>How much damage a QR code can take and still scan. L is smallest, H is most forgiving.</summary>
public enum QrErrorLevel { L, M, Q, H }

/// <summary>
/// A small QR code encoder: byte mode (UTF-8), versions 1 to 40, all four error levels. Pure managed code, so the PC
/// app can draw a pairing QR without any imaging library. The mask is the lowest-penalty one, scored on the symbol
/// before its format and version bits are written, and a tie goes to the lowest mask number.
/// </summary>
public static class QrCode
{
    // Error correction codewords per block and number of blocks, by level (L, M, Q, H) then version 1 to 40.
    private static readonly int[][] EccPerBlock =
    {
        new[] { 7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28, 28, 28, 30, 30, 26, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30 },
        new[] { 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28 },
        new[] { 13, 22, 18, 26, 18, 24, 18, 22, 20, 24, 28, 26, 24, 20, 30, 24, 28, 28, 26, 30, 28, 30, 30, 30, 30, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30 },
        new[] { 17, 28, 22, 16, 22, 28, 26, 26, 24, 28, 24, 28, 22, 24, 24, 30, 28, 28, 26, 28, 30, 24, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30 },
    };

    private static readonly int[][] BlockCount =
    {
        new[] { 1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8, 8, 9, 9, 10, 12, 12, 12, 13, 14, 15, 16, 17, 18, 19, 19, 20, 21, 22, 24, 25 },
        new[] { 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49 },
        new[] { 1, 1, 2, 2, 4, 4, 6, 6, 8, 8, 8, 10, 12, 16, 12, 17, 16, 18, 21, 20, 23, 23, 25, 27, 29, 34, 34, 35, 38, 40, 43, 45, 48, 51, 53, 56, 59, 62, 65, 68 },
        new[] { 1, 1, 2, 4, 4, 4, 5, 6, 8, 8, 11, 11, 16, 16, 18, 16, 19, 21, 25, 25, 25, 34, 30, 32, 35, 37, 40, 42, 45, 48, 51, 54, 57, 60, 63, 66, 70, 74, 77, 81 },
    };

    private static readonly int[] FormatLevelBits = { 1, 0, 3, 2 };

    /// <summary>
    /// Encodes the text as a QR code with the smallest version that fits. The result is indexed [x, y] (x is the
    /// column, y the row), true is a dark module, and there is no quiet zone. The version is (size - 17) / 4. Throws
    /// ArgumentException when the text is too long for version 40 at this level.
    /// </summary>
    public static bool[,] Encode(string text, QrErrorLevel level = QrErrorLevel.M)
    {
        ArgumentNullException.ThrowIfNull(text);
        var payload = Encoding.UTF8.GetBytes(text);
        var lv = (int)level;
        var version = 1;
        while (version <= 40 && 4 + CountBits(version) + 8 * payload.Length > DataCodewords(version, lv) * 8)
        {
            version++;
        }
        if (version > 40)
        {
            throw new ArgumentException("The text is too long for a QR code at this error level.", nameof(text));
        }

        var codewords = Interleave(DataBytes(payload, version, lv), version, lv);
        var size = 17 + 4 * version;
        var modules = new bool[size, size];
        var isFunction = new bool[size, size];
        DrawFunctionPatterns(modules, isFunction, version);
        PlaceData(modules, isFunction, codewords);

        var best = 0;
        var bestScore = int.MaxValue;
        for (var mask = 0; mask < 8; mask++)
        {
            ApplyMask(modules, isFunction, mask);
            var score = Penalty(modules);
            ApplyMask(modules, isFunction, mask);
            if (score < bestScore)
            {
                bestScore = score;
                best = mask;
            }
        }
        ApplyMask(modules, isFunction, best);
        DrawFormat(modules, isFunction, lv, best);
        DrawVersion(modules, isFunction, version);
        modules[8, size - 8] = true;
        return modules;
    }

    /// <summary>Writes the matrix as one line per row, '#' for dark and '.' for light, for tests.</summary>
    public static string ToText(bool[,] matrix)
    {
        var size = matrix.GetLength(0);
        var sb = new StringBuilder();
        for (var y = 0; y < size; y++)
        {
            if (y > 0)
            {
                sb.Append('\n');
            }
            for (var x = 0; x < size; x++)
            {
                sb.Append(matrix[x, y] ? '#' : '.');
            }
        }
        return sb.ToString();
    }

    private static int CountBits(int version) => version < 10 ? 8 : 16;

    private static int RawModules(int version)
    {
        var raw = (16 * version + 128) * version + 64;
        if (version >= 2)
        {
            var align = version / 7 + 2;
            raw -= (25 * align - 10) * align - 55;
            if (version >= 7)
            {
                raw -= 36;
            }
        }
        return raw;
    }

    private static int DataCodewords(int version, int lv) =>
        RawModules(version) / 8 - EccPerBlock[lv][version - 1] * BlockCount[lv][version - 1];

    /// <summary>The bit stream: byte-mode header, the bytes, a terminator, then the 0xEC and 0x11 pad bytes.</summary>
    private static byte[] DataBytes(byte[] payload, int version, int lv)
    {
        var data = new byte[DataCodewords(version, lv)];
        var pos = 0;
        void Put(int value, int count)
        {
            for (var i = count - 1; i >= 0; i--, pos++)
            {
                data[pos >> 3] |= (byte)(((value >> i) & 1) << (7 - (pos & 7)));
            }
        }
        Put(0b0100, 4);
        Put(payload.Length, CountBits(version));
        foreach (var b in payload)
        {
            Put(b, 8);
        }
        pos = Math.Min(data.Length * 8, pos + 4);
        pos = (pos + 7) & ~7;
        for (var pad = 0xEC; pos < data.Length * 8; pad ^= 0xEC ^ 0x11)
        {
            Put(pad, 8);
        }
        return data;
    }

    /// <summary>Splits the data into blocks, adds Reed-Solomon codewords to each, and interleaves them.</summary>
    private static byte[] Interleave(byte[] data, int version, int lv)
    {
        var blocks = BlockCount[lv][version - 1];
        var eccLen = EccPerBlock[lv][version - 1];
        var rawCodewords = RawModules(version) / 8;
        var shortBlocks = blocks - rawCodewords % blocks;
        var shortLen = rawCodewords / blocks;
        var divisor = ReedSolomonDivisor(eccLen);
        var dataParts = new byte[blocks][];
        var eccParts = new byte[blocks][];
        for (int i = 0, offset = 0; i < blocks; i++)
        {
            var len = shortLen - eccLen + (i < shortBlocks ? 0 : 1);
            dataParts[i] = data[offset..(offset + len)];
            eccParts[i] = ReedSolomonRemainder(dataParts[i], divisor);
            offset += len;
        }
        var result = new List<byte>(rawCodewords);
        for (var i = 0; i <= shortLen - eccLen; i++)
        {
            for (var j = 0; j < blocks; j++)
            {
                if (i < dataParts[j].Length)
                {
                    result.Add(dataParts[j][i]);
                }
            }
        }
        for (var i = 0; i < eccLen; i++)
        {
            for (var j = 0; j < blocks; j++)
            {
                result.Add(eccParts[j][i]);
            }
        }
        return result.ToArray();
    }

    /// <summary>Multiplies in GF(256) with the QR polynomial 0x11D.</summary>
    private static int Multiply(int x, int y)
    {
        var z = 0;
        for (var i = 7; i >= 0; i--)
        {
            z = (z << 1) ^ ((z >> 7) * 0x11D);
            z ^= ((y >> i) & 1) * x;
        }
        return z;
    }

    /// <summary>The generator polynomial's coefficients, highest power first and without the leading 1.</summary>
    private static byte[] ReedSolomonDivisor(int degree)
    {
        var result = new byte[degree];
        result[degree - 1] = 1;
        var root = 1;
        for (var i = 0; i < degree; i++)
        {
            for (var j = 0; j < degree; j++)
            {
                result[j] = (byte)Multiply(result[j], root);
                if (j + 1 < degree)
                {
                    result[j] ^= result[j + 1];
                }
            }
            root = Multiply(root, 2);
        }
        return result;
    }

    private static byte[] ReedSolomonRemainder(byte[] data, byte[] divisor)
    {
        var result = new byte[divisor.Length];
        foreach (var b in data)
        {
            var factor = b ^ result[0];
            Array.Copy(result, 1, result, 0, result.Length - 1);
            result[^1] = 0;
            for (var i = 0; i < result.Length; i++)
            {
                result[i] ^= (byte)Multiply(divisor[i], factor);
            }
        }
        return result;
    }

    private static void Set(bool[,] modules, bool[,] isFunction, int x, int y, bool dark)
    {
        if (x >= 0 && y >= 0 && x < modules.GetLength(0) && y < modules.GetLength(0))
        {
            modules[x, y] = dark;
            isFunction[x, y] = true;
        }
    }

    /// <summary>Finders, timing, alignment, and the format, version and dark-module spots (left light for now).</summary>
    private static void DrawFunctionPatterns(bool[,] m, bool[,] f, int version)
    {
        var size = m.GetLength(0);
        for (var i = 0; i < size; i++)
        {
            Set(m, f, 6, i, i % 2 == 0);
            Set(m, f, i, 6, i % 2 == 0);
        }
        foreach (var (cx, cy) in new[] { (3, 3), (size - 4, 3), (3, size - 4) })
        {
            for (var dy = -4; dy <= 4; dy++)
            {
                for (var dx = -4; dx <= 4; dx++)
                {
                    var ring = Math.Max(Math.Abs(dx), Math.Abs(dy));
                    Set(m, f, cx + dx, cy + dy, ring != 2 && ring != 4);
                }
            }
        }
        var spots = AlignmentPositions(version, size);
        for (var i = 0; i < spots.Count; i++)
        {
            for (var j = 0; j < spots.Count; j++)
            {
                var corner = (i == 0 && j == 0) || (i == 0 && j == spots.Count - 1) || (i == spots.Count - 1 && j == 0);
                if (corner)
                {
                    continue;
                }
                for (var dy = -2; dy <= 2; dy++)
                {
                    for (var dx = -2; dx <= 2; dx++)
                    {
                        Set(m, f, spots[i] + dx, spots[j] + dy, Math.Max(Math.Abs(dx), Math.Abs(dy)) != 1);
                    }
                }
            }
        }
        DrawFormat(m, f, 0, 0, blank: true);
        DrawVersion(m, f, version, blank: true);
        Set(m, f, 8, size - 8, false);
    }

    private static List<int> AlignmentPositions(int version, int size)
    {
        var result = new List<int>();
        if (version == 1)
        {
            return result;
        }
        var count = version / 7 + 2;
        var step = version == 32 ? 26 : (version * 4 + count * 2 + 1) / (count * 2 - 2) * 2;
        result.Add(6);
        for (int i = 0, pos = size - 7; i < count - 1; i++, pos -= step)
        {
            result.Insert(1, pos);
        }
        return result;
    }

    /// <summary>Writes the 15 format bits (level and mask, with error correction) in both places.</summary>
    private static void DrawFormat(bool[,] m, bool[,] f, int lv, int mask, bool blank = false)
    {
        var size = m.GetLength(0);
        var data = FormatLevelBits[lv] << 3 | mask;
        var rem = data;
        for (var i = 0; i < 10; i++)
        {
            rem = (rem << 1) ^ ((rem >> 9) * 0x537);
        }
        var bits = blank ? 0 : (data << 10 | rem) ^ 0x5412;
        bool Bit(int i) => ((bits >> i) & 1) != 0;
        for (var i = 0; i <= 5; i++)
        {
            Set(m, f, 8, i, Bit(i));
        }
        Set(m, f, 8, 7, Bit(6));
        Set(m, f, 8, 8, Bit(7));
        Set(m, f, 7, 8, Bit(8));
        for (var i = 9; i < 15; i++)
        {
            Set(m, f, 14 - i, 8, Bit(i));
        }
        for (var i = 0; i < 8; i++)
        {
            Set(m, f, size - 1 - i, 8, Bit(i));
        }
        for (var i = 8; i < 15; i++)
        {
            Set(m, f, 8, size - 15 + i, Bit(i));
        }
    }

    /// <summary>Writes the 18 version bits in both corners, for versions 7 and up.</summary>
    private static void DrawVersion(bool[,] m, bool[,] f, int version, bool blank = false)
    {
        if (version < 7)
        {
            return;
        }
        var size = m.GetLength(0);
        var rem = version;
        for (var i = 0; i < 12; i++)
        {
            rem = (rem << 1) ^ ((rem >> 11) * 0x1F25);
        }
        var bits = blank ? 0 : version << 12 | rem;
        for (var i = 0; i < 18; i++)
        {
            var dark = ((bits >> i) & 1) != 0;
            Set(m, f, size - 11 + i % 3, i / 3, dark);
            Set(m, f, i / 3, size - 11 + i % 3, dark);
        }
    }

    /// <summary>Lays the codewords in the zigzag of two-column strips, right to left, skipping function modules.</summary>
    private static void PlaceData(bool[,] m, bool[,] f, byte[] codewords)
    {
        var size = m.GetLength(0);
        var bit = 0;
        for (var right = size - 1; right >= 1; right -= 2)
        {
            if (right == 6)
            {
                right = 5;
            }
            for (var vert = 0; vert < size; vert++)
            {
                for (var j = 0; j < 2; j++)
                {
                    var x = right - j;
                    var y = ((right + 1) & 2) == 0 ? size - 1 - vert : vert;
                    if (!f[x, y] && bit < codewords.Length * 8)
                    {
                        m[x, y] = ((codewords[bit >> 3] >> (7 - (bit & 7))) & 1) != 0;
                        bit++;
                    }
                }
            }
        }
    }

    /// <summary>Flips the data modules the mask covers. Applying it twice undoes it.</summary>
    private static void ApplyMask(bool[,] m, bool[,] f, int mask)
    {
        var size = m.GetLength(0);
        for (var y = 0; y < size; y++)
        {
            for (var x = 0; x < size; x++)
            {
                var flip = mask switch
                {
                    0 => (x + y) % 2 == 0,
                    1 => y % 2 == 0,
                    2 => x % 3 == 0,
                    3 => (x + y) % 3 == 0,
                    4 => (x / 3 + y / 2) % 2 == 0,
                    5 => x * y % 2 + x * y % 3 == 0,
                    6 => (x * y % 2 + x * y % 3) % 2 == 0,
                    _ => ((x + y) % 2 + x * y % 3) % 2 == 0,
                };
                if (flip && !f[x, y])
                {
                    m[x, y] ^= true;
                }
            }
        }
    }

    /// <summary>The standard four penalty rules: runs, 2x2 blocks, finder-like 1:1:3:1:1 runs, and dark balance.</summary>
    private static int Penalty(bool[,] m)
    {
        var size = m.GetLength(0);
        var score = 0;
        var dark = 0;
        var line = new bool[size];
        for (var pass = 0; pass < 2; pass++)
        {
            for (var a = 0; a < size; a++)
            {
                for (var b = 0; b < size; b++)
                {
                    line[b] = pass == 0 ? m[b, a] : m[a, b];
                }
                score += LinePenalty(line);
            }
        }
        for (var y = 0; y < size; y++)
        {
            for (var x = 0; x < size; x++)
            {
                dark += m[x, y] ? 1 : 0;
                if (x > 0 && y > 0 && m[x, y] == m[x - 1, y] && m[x, y] == m[x, y - 1] && m[x, y] == m[x - 1, y - 1])
                {
                    score += 3;
                }
            }
        }
        return score + 10 * (int)(Math.Abs(dark * 100.0 / (size * size) - 50) / 5);
    }

    /// <summary>Penalty for one row or column: long runs, plus dark-light-dark-dark-dark-light-dark with 4 light beside it.</summary>
    private static int LinePenalty(bool[] line)
    {
        var score = 0;
        for (int i = 0, run = 0; i <= line.Length; i++)
        {
            if (i < line.Length && i > 0 && line[i] == line[i - 1])
            {
                run++;
                continue;
            }
            score += run >= 5 ? run - 2 : 0;
            run = 1;
        }
        bool[] finder = { true, false, true, true, true, false, true };
        bool Light(int from, int to)
        {
            for (var i = Math.Max(from, 0); i < Math.Min(to, line.Length); i++)
            {
                if (line[i])
                {
                    return false;
                }
            }
            return true;
        }
        for (var i = 0; i + 7 <= line.Length;)
        {
            if (!line.AsSpan(i, 7).SequenceEqual(finder))
            {
                i++;
            }
            else if (Light(i - 4, i) || Light(i + 7, i + 11))
            {
                score += 40;
                i += 7;
            }
            else
            {
                i += 4;
            }
        }
        return score;
    }
}
