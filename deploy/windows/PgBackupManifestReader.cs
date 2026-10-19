using System;
using System.Collections.Generic;
using System.Globalization;
using System.Diagnostics;
using System.Threading;
using System.Threading.Tasks;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;

namespace Eam.Deployment
{
    // Q-385：只接收获准公有PEM，私钥配对由实际锁定Caddy validate检查。
    public static class HostMonitorCertificateReader
    {
        private const int MaximumBytes = 1048576;
        private const int MaximumCertificateBytes = 65536;
        private const int MaximumCertificates = 128;
        public static void AssertServerPem(string pem, string leafSha256, string literalAddress, DateTimeOffset instant)
        {
            if (leafSha256 == null || !Regex.IsMatch(leafSha256, @"\A[a-fA-F0-9]{64}\z")) throw Invalid();
            System.Net.IPAddress address;
            if (literalAddress == null || !System.Net.IPAddress.TryParse(literalAddress, out address)) throw Invalid();
            byte[] expectedAddress = address.GetAddressBytes();
            if (expectedAddress.Length == 4)
            {
                if (!Regex.IsMatch(literalAddress, @"\A(?:0|[1-9][0-9]{0,2})(?:\.(?:0|[1-9][0-9]{0,2})){3}\z") ||
                    !(expectedAddress[0] == 10 || expectedAddress[0] == 172 && expectedAddress[1] >= 16 && expectedAddress[1] <= 31 ||
                    expectedAddress[0] == 192 && expectedAddress[1] == 168)) throw Invalid();
            }
            else if (expectedAddress.Length != 16 || !Regex.IsMatch(literalAddress, @"\A[0-9A-Fa-f:]+\z") ||
                (expectedAddress[0] & 254) != 252) throw Invalid();
            var certificates = ReadPem(pem);
            byte[] digest = null, leafBytes = null;
            try
            {
                var leaf = certificates[0];
                AssertCertificate(leaf, instant, false);
                leafBytes = leaf.RawData;
                using (var sha = SHA256.Create()) digest = sha.ComputeHash(leafBytes);
                if (!String.Equals(BitConverter.ToString(digest).Replace("-", ""), leafSha256, StringComparison.OrdinalIgnoreCase)) throw Invalid();
                System.Security.Cryptography.X509Certificates.X509Extension san = null;
                foreach (System.Security.Cryptography.X509Certificates.X509Extension extension in leaf.Extensions)
                    if (extension.Oid.Value == "2.5.29.17") san = extension;
                if (san == null || !MatchesIpSan(san.RawData, expectedAddress)) throw Invalid();
                for (int index = 1; index < certificates.Count; index++) AssertCertificate(certificates[index], instant, true);
            }
            finally
            {
                if (digest != null) Array.Clear(digest, 0, digest.Length);
                if (leafBytes != null) Array.Clear(leafBytes, 0, leafBytes.Length);
                foreach (var certificate in certificates) certificate.Dispose();
            }
        }
        public static void AssertClientCaPem(string pem, DateTimeOffset instant)
        {
            var certificates = ReadPem(pem);
            try { foreach (var certificate in certificates) AssertCertificate(certificate, instant, true); }
            finally { foreach (var certificate in certificates) certificate.Dispose(); }
        }
        private static List<System.Security.Cryptography.X509Certificates.X509Certificate2> ReadPem(string pem)
        {
            if (pem == null || pem.Length == 0 || pem.Length > MaximumBytes) throw Invalid();
            var result = new List<System.Security.Cryptography.X509Certificates.X509Certificate2>();
            var block = new Regex(@"\G\s*-----BEGIN CERTIFICATE-----\s*([A-Za-z0-9+/=\r\n]+?)\s*-----END CERTIFICATE-----", RegexOptions.CultureInvariant);
            int position = 0;
            bool accepted = false;
            try
            {
                while (position < pem.Length && !String.IsNullOrWhiteSpace(pem.Substring(position)))
                {
                    if (result.Count >= MaximumCertificates) throw Invalid();
                    var match = block.Match(pem, position);
                    if (!match.Success || match.Index != position || match.Groups[1].Length > 131072) throw Invalid();
                    byte[] bytes = null;
                    System.Security.Cryptography.X509Certificates.X509Certificate2 certificate = null;
                    try
                    {
                        bytes = Convert.FromBase64String(match.Groups[1].Value);
                        if (bytes.Length == 0 || bytes.Length > MaximumCertificateBytes ||
                            System.Security.Cryptography.X509Certificates.X509Certificate2.GetCertContentType(bytes) !=
                            System.Security.Cryptography.X509Certificates.X509ContentType.Cert) throw Invalid();
                        certificate = new System.Security.Cryptography.X509Certificates.X509Certificate2(bytes);
                        if (certificate.HasPrivateKey || !Same(bytes, certificate.RawData)) throw Invalid();
                        result.Add(certificate); certificate = null;
                    }
                    finally
                    {
                        if (certificate != null) certificate.Dispose();
                        if (bytes != null) Array.Clear(bytes, 0, bytes.Length);
                    }
                    position = match.Index + match.Length;
                }
                if (result.Count == 0) throw Invalid();
                accepted = true;
                return result;
            }
            finally { if (!accepted) foreach (var certificate in result) certificate.Dispose(); }
        }
        private static void AssertCertificate(System.Security.Cryptography.X509Certificates.X509Certificate2 certificate,
            DateTimeOffset instant, bool expectedCa)
        {
            if (instant.UtcDateTime < certificate.NotBefore.ToUniversalTime() || instant.UtcDateTime > certificate.NotAfter.ToUniversalTime()) throw Invalid();
            string algorithm = certificate.SignatureAlgorithm.Value;
            if (algorithm != "1.2.840.113549.1.1.11" && algorithm != "1.2.840.113549.1.1.12" && algorithm != "1.2.840.113549.1.1.13" &&
                algorithm != "1.2.840.10045.4.3.2" && algorithm != "1.2.840.10045.4.3.3" && algorithm != "1.2.840.10045.4.3.4") throw Invalid();
            bool constraints = false, ca = false, usages = false, signing = false, digital = false, server = false;
            var seen = new HashSet<string>(StringComparer.Ordinal);
            foreach (System.Security.Cryptography.X509Certificates.X509Extension extension in certificate.Extensions)
            {
                if (extension.Oid == null || !seen.Add(extension.Oid.Value)) throw Invalid();
                string oid = extension.Oid.Value;
                if (extension.Critical && oid != "2.5.29.19" && oid != "2.5.29.15" && oid != "2.5.29.37" &&
                    oid != "2.5.29.17" && oid != "2.5.29.14" && oid != "2.5.29.35") throw Invalid();
                if (oid == "2.5.29.19")
                {
                    constraints = true;
                    ca = new System.Security.Cryptography.X509Certificates.X509BasicConstraintsExtension(extension, extension.Critical).CertificateAuthority;
                }
                if (oid == "2.5.29.15")
                {
                    usages = true;
                    var flags = new System.Security.Cryptography.X509Certificates.X509KeyUsageExtension(extension, extension.Critical).KeyUsages;
                    signing = (flags & System.Security.Cryptography.X509Certificates.X509KeyUsageFlags.KeyCertSign) != 0;
                    digital = (flags & System.Security.Cryptography.X509Certificates.X509KeyUsageFlags.DigitalSignature) != 0;
                }
                if (oid == "2.5.29.37")
                    foreach (Oid usage in new System.Security.Cryptography.X509Certificates.X509EnhancedKeyUsageExtension(extension, extension.Critical).EnhancedKeyUsages)
                        if (usage.Value == "1.3.6.1.5.5.7.3.1") server = true;
            }
            if (!constraints || ca != expectedCa || !usages || (expectedCa ? !signing : signing || !digital || !server)) throw Invalid();
        }
        private static bool MatchesIpSan(byte[] data, byte[] expected)
        {
            if (data == null || data.Length == 0 || data.Length > MaximumCertificateBytes) throw Invalid();
            int offset = 0;
            if (data[offset++] != 0x30) throw Invalid();
            int size = DerLength(data, ref offset);
            if (size != data.Length - offset) throw Invalid();
            bool matched = false;
            int names = 0;
            while (offset < data.Length)
            {
                if (++names > MaximumCertificates) throw Invalid();
                int tag = data[offset++];
                if (tag != 0xa0 && tag != 0x81 && tag != 0x82 && tag != 0xa3 && tag != 0xa4 && tag != 0xa5 && tag != 0x86 && tag != 0x87 && tag != 0x88) throw Invalid();
                int length = DerLength(data, ref offset);
                if (length <= 0 || length > data.Length - offset) throw Invalid();
                if (tag == 0x87)
                {
                    if (length != 4 && length != 16) throw Invalid();
                    if (length == expected.Length)
                    {
                        bool equal = true;
                        for (int index = 0; index < length; index++) if (data[offset + index] != expected[index]) equal = false;
                        matched |= equal;
                    }
                }
                offset += length;
            }
            return matched;
        }
        private static int DerLength(byte[] data, ref int offset)
        {
            if (offset >= data.Length) throw Invalid();
            int first = data[offset++];
            if (first < 128) return first;
            int count = first & 127;
            if (count == 0 || count > 3 || count > data.Length - offset || data[offset] == 0) throw Invalid();
            int length = 0;
            for (int index = 0; index < count; index++) length = (length << 8) | data[offset++];
            if (length < 128 || length > MaximumCertificateBytes) throw Invalid();
            return length;
        }
        private static bool Same(byte[] left, byte[] right)
        {
            if (left.Length != right.Length) return false;
            for (int index = 0; index < left.Length; index++) if (left[index] != right[index]) return false;
            return true;
        }
        private static InvalidDataException Invalid() { return new InvalidDataException("主机监测公有证书材料未确认。"); }
    }

    // Q-321：仅解析独立摘要批准的公有DER根；不联网、不写证书库。
    public static class BrowserRootCertificateReader
    {
        [System.Runtime.InteropServices.DllImport("crypt32.dll", SetLastError = true)]
        [return: System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.Bool)]
        private static extern bool CryptVerifyCertificateSignatureEx(IntPtr provider, uint encoding,
            uint subjectType, IntPtr subject, uint issuerType, IntPtr issuer, uint flags, IntPtr extra);
        public static bool SameRaw(System.Security.Cryptography.X509Certificates.X509Certificate2 left,
            System.Security.Cryptography.X509Certificates.X509Certificate2 right)
        {
            return SameBytes(left.RawData, right.RawData);
        }
        private static bool SameBytes(byte[] left, byte[] right)
        {
            if (left.Length != right.Length) return false;
            for (int index = 0; index < left.Length; index++) if (left[index] != right[index]) return false;
            return true;
        }
        public static System.Security.Cryptography.X509Certificates.X509Certificate2 Read(Stream input,
            string expectedSha256, DateTimeOffset instant)
        {
            if (input == null || !input.CanRead || !input.CanSeek || expectedSha256 == null ||
                !Regex.IsMatch(expectedSha256, "\\A[a-fA-F0-9]{64}\\z")) throw new InvalidDataException("根证书材料或批准摘要无效。");
            long length = input.Length;
            if (length <= 0 || length > 1048576 || input.Position != 0) throw new InvalidDataException("根证书材料超过预算。");
            byte[] bytes = null, buffer = new byte[8192];
            System.Security.Cryptography.X509Certificates.X509Certificate2 certificate = null;
            try
            {
                using (var bounded = new ReleaseMemberReadStream(input, length, 1048576))
                using (var material = new MemoryStream())
                {
                    int read;
                    while ((read = bounded.Read(buffer, 0, buffer.Length)) != 0) material.Write(buffer, 0, read);
                    bounded.CheckComplete();
                    if (input.Length != length || input.Position != length) throw new InvalidDataException("根证书材料读取期间变化。");
                    bytes = material.ToArray();
                }
                using (var sha = SHA256.Create())
                    if (!String.Equals(BitConverter.ToString(sha.ComputeHash(bytes)).Replace("-", ""), expectedSha256, StringComparison.OrdinalIgnoreCase))
                        throw new InvalidDataException("根证书批准摘要不匹配。");
                if (System.Security.Cryptography.X509Certificates.X509Certificate2.GetCertContentType(bytes) !=
                    System.Security.Cryptography.X509Certificates.X509ContentType.Cert) throw new InvalidDataException("只接受单一公有DER证书。");
                certificate = new System.Security.Cryptography.X509Certificates.X509Certificate2(bytes);
                if (certificate.HasPrivateKey || !SameBytes(bytes, certificate.RawData) ||
                    !SameBytes(certificate.SubjectName.RawData, certificate.IssuerName.RawData) ||
                    instant.UtcDateTime < certificate.NotBefore.ToUniversalTime() || instant.UtcDateTime > certificate.NotAfter.ToUniversalTime())
                    throw new InvalidDataException("根证书格式、身份或有效期不符。");
                string algorithm = certificate.SignatureAlgorithm.Value;
                if (algorithm != "1.2.840.113549.1.1.11" && algorithm != "1.2.840.113549.1.1.12" && algorithm != "1.2.840.113549.1.1.13" &&
                    algorithm != "1.2.840.10045.4.3.2" && algorithm != "1.2.840.10045.4.3.3" && algorithm != "1.2.840.10045.4.3.4")
                    throw new InvalidDataException("根证书签名算法不符合接收标准。");
                bool ca = false, signing = false;
                var seen = new HashSet<string>(StringComparer.Ordinal);
                foreach (System.Security.Cryptography.X509Certificates.X509Extension extension in certificate.Extensions)
                {
                    if (extension.Oid == null || !seen.Add(extension.Oid.Value)) throw new InvalidDataException("根证书扩展重复或无效。");
                    if (extension.Oid.Value == "2.5.29.19")
                        ca = new System.Security.Cryptography.X509Certificates.X509BasicConstraintsExtension(extension, extension.Critical).CertificateAuthority;
                    if (extension.Oid.Value == "2.5.29.15")
                        signing = (new System.Security.Cryptography.X509Certificates.X509KeyUsageExtension(extension, extension.Critical).KeyUsages &
                            System.Security.Cryptography.X509Certificates.X509KeyUsageFlags.KeyCertSign) != 0;
                }
                if (!ca || !signing || !CryptVerifyCertificateSignatureEx(IntPtr.Zero, 1, 2, certificate.Handle, 2, certificate.Handle, 1, IntPtr.Zero))
                    throw new InvalidDataException("根证书CA用途或离线自签验证失败。");
                var result = certificate; certificate = null; return result;
            }
            finally
            {
                try { if (certificate != null) certificate.Dispose(); }
                finally { Array.Clear(buffer, 0, buffer.Length); if (bytes != null) Array.Clear(bytes, 0, bytes.Length); }
            }
        }
    }

    // Q-319：实际解压字节计量，不信任成员声明；源流由调用方关闭。
    public sealed class ReleaseMemberReadStream : Stream
    {
        private readonly Stream source;
        private readonly long expected;
        private long consumed;
        private bool eof;
        private bool disposed;
        public ReleaseMemberReadStream(Stream source, long declared, long maximum)
        {
            if (source == null || !source.CanRead || declared < 0 || maximum < 0 || declared > maximum)
                throw new InvalidDataException("制品成员声明超过读取预算。");
            this.source = source; expected = declared;
        }
        public override int Read(byte[] buffer, int offset, int count)
        {
            if (disposed) throw new ObjectDisposedException("ReleaseMemberReadStream");
            if (buffer == null) throw new ArgumentNullException("buffer");
            if (offset < 0 || count < 0 || offset > buffer.Length - count) throw new ArgumentOutOfRangeException();
            if (count == 0) return 0;
            int wanted = (int)Math.Min((long)count, expected - consumed + 1);
            int read = source.Read(buffer, offset, wanted);
            if (read < 0 || read > wanted || read > expected - consumed) throw new InvalidDataException("制品成员实际读取超过声明。");
            consumed += read;
            if (read == 0) { eof = true; if (consumed != expected) throw new InvalidDataException("制品成员实际长度不足。"); }
            return read;
        }
        public void CheckComplete()
        {
            if (!eof || consumed != expected) throw new InvalidDataException("制品成员尚未完整读取。");
        }
        protected override void Dispose(bool disposing) { disposed = true; base.Dispose(disposing); }
        public override bool CanRead { get { return !disposed; } }
        public override bool CanSeek { get { return false; } }
        public override bool CanWrite { get { return false; } }
        public override long Length { get { throw new NotSupportedException(); } }
        public override long Position { get { throw new NotSupportedException(); } set { throw new NotSupportedException(); } }
        public override void Flush() { }
        public override long Seek(long offset, SeekOrigin origin) { throw new NotSupportedException(); }
        public override void SetLength(long value) { throw new NotSupportedException(); }
        public override void Write(byte[] buffer, int offset, int count) { throw new NotSupportedException(); }
    }
    public static class ReleaseArtifactReader
    {
        public static string ReadBuildText(Stream source, long declared)
        {
            byte[] buffer = new byte[8192];
            byte[] bytes = null;
            try
            {
                using (var bounded = new ReleaseMemberReadStream(source, declared, 65536))
                using (var result = new MemoryStream())
                {
                    int read;
                    while ((read = bounded.Read(buffer, 0, buffer.Length)) != 0) result.Write(buffer, 0, read);
                    bounded.CheckComplete(); bytes = result.ToArray();
                    string text = new UTF8Encoding(false, true).GetString(bytes);
                    return text.Length > 0 && text[0] == '\ufeff' ? text.Substring(1) : text;
                }
            }
            finally { Array.Clear(buffer, 0, buffer.Length); if (bytes != null) Array.Clear(bytes, 0, bytes.Length); }
        }
        public static string HashJar(Stream source, long expectedLength)
        {
            return HashArtifact(source, expectedLength);
        }
        // Q-320：原JAR入口保留，APK也使用同句柄有界摘要。
        public static string HashArtifact(Stream source, long expectedLength)
        {
            if (source == null || !source.CanSeek || expectedLength < 0 || expectedLength > 1073741824 || source.Length != expectedLength)
                throw new InvalidDataException("制品读取长度与初始身份不符。");
            source.Position = 0;
            byte[] buffer = new byte[65536];
            try
            {
                using (var bounded = new ReleaseMemberReadStream(source, expectedLength, 1073741824))
                using (var sha = SHA256.Create())
                {
                    int read;
                    while ((read = bounded.Read(buffer, 0, buffer.Length)) != 0) sha.TransformBlock(buffer, 0, read, buffer, 0);
                    bounded.CheckComplete();
                    if (source.Length != expectedLength || source.Position != expectedLength) throw new InvalidDataException("制品摘要期间长度改变。");
                    sha.TransformFinalBlock(new byte[0], 0, 0);
                    return BitConverter.ToString(sha.Hash).Replace("-", "").ToLowerInvariant();
                }
            }
            finally { Array.Clear(buffer, 0, buffer.Length); }
        }
    }

    // Q-317：SHA已核对的同句柄，先限制中央目录资源，再交给ZipArchive。
    public static class ZipDirectoryPreflight
    {
        private static Exception InvalidZip() { return new InvalidDataException("发布ZIP中央目录结构或资源预算不符，拒绝打开。"); }
        private static uint U32(byte[] data, int at)
        {
            return (uint)data[at] | ((uint)data[at + 1] << 8) | ((uint)data[at + 2] << 16) | ((uint)data[at + 3] << 24);
        }
        private static int U16(byte[] data, int at) { return data[at] | (data[at + 1] << 8); }
        private static long I64(byte[] data, int at)
        {
            ulong value = U32(data, at) | ((ulong)U32(data, at + 4) << 32);
            if (value > Int64.MaxValue) throw InvalidZip();
            return (long)value;
        }
        private static void Read(Stream input, byte[] buffer, int size, long end)
        {
            if (size < 0 || input.Position < 0 || input.Position > end || size > end - input.Position) throw InvalidZip();
            int got = 0;
            while (got < size) { int read = input.Read(buffer, got, size - got); if (read <= 0) throw InvalidZip(); got += read; }
        }
        private static void Skip(Stream input, long size, long end)
        {
            if (size < 0 || input.Position < 0 || input.Position > end || size > end - input.Position) throw InvalidZip();
            input.Position += size;
        }
        private static void Match(long ordinary, long sentinel, long extended)
        {
            if (ordinary != sentinel && ordinary != extended) throw InvalidZip();
        }
        public static int Validate(Stream input)
        {
            if (input == null || !input.CanRead || !input.CanSeek) throw InvalidZip();
            long length = input.Length;
            if (length < 22) throw InvalidZip();
            byte[] tail = new byte[(int)Math.Min(length, 65557L)];
            byte[] header = new byte[56];
            byte[] extra = new byte[65535];
            try
            {
                long tailStart = length - tail.Length;
                input.Position = tailStart;
                Read(input, tail, tail.Length, length);
                int endAt = -1;
                // 采用最末签名，避免预检和框架选择不同的结束记录。
                for (int at = tail.Length - 22; at >= 0; at--)
                    if (U32(tail, at) == 0x06054b50) { endAt = at; break; }
                if (endAt < 0 || endAt + 22 + U16(tail, endAt + 20) != tail.Length) throw InvalidZip();
                long endOffset = tailStart + endAt;
                int disk = U16(tail, endAt + 4), directoryDisk = U16(tail, endAt + 6);
                long diskCount = U16(tail, endAt + 8), count = U16(tail, endAt + 10);
                long size = U32(tail, endAt + 12), offset = U32(tail, endAt + 16);
                if ((disk != 0 && disk != 65535) || (directoryDisk != 0 && directoryDisk != 65535)) throw InvalidZip();
                long recordsEnd = endOffset;
                bool locator = false;
                if (endOffset >= 20)
                {
                    input.Position = endOffset - 20;
                    Read(input, header, 20, endOffset);
                    locator = U32(header, 0) == 0x07064b50;
                }
                if (locator)
                {
                    if (U32(header, 4) != 0 || U32(header, 16) != 1) throw InvalidZip();
                    long zip64Offset = I64(header, 8), locatorOffset = endOffset - 20;
                    if (zip64Offset > locatorOffset || locatorOffset - zip64Offset < 56) throw InvalidZip();
                    input.Position = zip64Offset;
                    Read(input, header, 56, locatorOffset);
                    long recordSize = I64(header, 4);
                    if (U32(header, 0) != 0x06064b50 || recordSize < 44 || recordSize - 44 > 1048576 ||
                        recordSize != locatorOffset - zip64Offset - 12 || U32(header, 16) != 0 || U32(header, 20) != 0)
                        throw InvalidZip();
                    long extendedDiskCount = I64(header, 24), extendedCount = I64(header, 32);
                    long extendedSize = I64(header, 40), extendedOffset = I64(header, 48);
                    Match(disk, 65535, 0); Match(directoryDisk, 65535, 0);
                    Match(diskCount, 65535, extendedDiskCount); Match(count, 65535, extendedCount);
                    Match(size, UInt32.MaxValue, extendedSize); Match(offset, UInt32.MaxValue, extendedOffset);
                    diskCount = extendedDiskCount; count = extendedCount; size = extendedSize; offset = extendedOffset;
                    recordsEnd = zip64Offset;
                }
                // 普通ZIP恰好65535成员可以不含ZIP64；32位大小/偏移仍须可表示。
                else if (disk != 0 || directoryDisk != 0 || size == UInt32.MaxValue || offset == UInt32.MaxValue)
                    throw InvalidZip();
                if (count != diskCount || count > 100000 || size > 67108864 || offset > recordsEnd || size != recordsEnd - offset)
                    throw InvalidZip();
                long directoryEnd = offset + size, expanded = 0;
                input.Position = offset;
                for (long index = 0; index < count; index++)
                {
                    Read(input, header, 46, directoryEnd);
                    if (U32(header, 0) != 0x02014b50) throw InvalidZip();
                    int nameSize = U16(header, 28), extraSize = U16(header, 30), commentSize = U16(header, 32);
                    int memberDisk = U16(header, 34);
                    long compressed = U32(header, 20), uncompressed = U32(header, 24), localOffset = U32(header, 42);
                    if (nameSize == 0 || (long)nameSize + extraSize + commentSize > directoryEnd - input.Position)
                        throw InvalidZip();
                    Skip(input, nameSize, directoryEnd);
                    Read(input, extra, extraSize, directoryEnd);
                    bool needUncompressed = uncompressed == UInt32.MaxValue, needCompressed = compressed == UInt32.MaxValue;
                    bool needOffset = localOffset == UInt32.MaxValue, needDisk = memberDisk == 65535, found = false;
                    int cursor = 0;
                    while (cursor < extraSize)
                    {
                        if (extraSize - cursor < 4) throw InvalidZip();
                        int tag = U16(extra, cursor), bytes = U16(extra, cursor + 2);
                        cursor += 4;
                        if (bytes > extraSize - cursor) throw InvalidZip();
                        if (tag == 1)
                        {
                            if (found) throw InvalidZip();
                            found = true;
                            int required = (needUncompressed ? 8 : 0) + (needCompressed ? 8 : 0) + (needOffset ? 8 : 0) + (needDisk ? 4 : 0);
                            if (bytes != required) throw InvalidZip();
                            int field = cursor;
                            if (needUncompressed) { uncompressed = I64(extra, field); field += 8; }
                            if (needCompressed) { compressed = I64(extra, field); field += 8; }
                            if (needOffset) { localOffset = I64(extra, field); field += 8; }
                            if (needDisk && U32(extra, field) != 0) throw InvalidZip();
                        }
                        cursor += bytes;
                    }
                    if (((needUncompressed || needCompressed || needOffset || needDisk) && !found) ||
                        (!needDisk && memberDisk != 0) || uncompressed > 1073741824 || uncompressed > 4294967296L - expanded ||
                        localOffset > offset || offset - localOffset < 30 || compressed > offset - localOffset - 30)
                        throw InvalidZip();
                    expanded += uncompressed;
                    Skip(input, commentSize, directoryEnd);
                }
                if (input.Position != directoryEnd)
                {
                    Read(input, header, 6, directoryEnd);
                    if (U32(header, 0) != 0x05054b50 || U16(header, 4) != directoryEnd - input.Position) throw InvalidZip();
                    Skip(input, U16(header, 4), directoryEnd);
                }
                if (input.Position != directoryEnd || input.Length != length) throw InvalidZip();
                input.Position = 0;
                return (int)count;
            }
            finally { Array.Clear(tail, 0, tail.Length); Array.Clear(header, 0, header.Length); Array.Clear(extra, 0, extra.Length); }
        }
    }

    // Q-312：仅受保护本机状态根内的新临时段；不访问源业务文件。
    public sealed class ArchiveTreeDigestBuilder : IDisposable
    {
        private readonly string scratch;
        private readonly UTF8Encoding encoding = new UTF8Encoding(false, true);
        private readonly SortedDictionary<string, byte[]> buffer = new SortedDictionary<string, byte[]>(StringComparer.Ordinal);
        private readonly List<List<Run>> levels = new List<List<Run>>();
        private readonly HashSet<Run> active = new HashSet<Run>();
        private long bufferedBytes;
        private long count;
        private bool finished;
        private bool disposed;
        public long FileCount { get { return count; } }
        private static Exception InvalidTree() { return new InvalidDataException("归档树摘要排序或临时流失败，拒绝完成标记。"); }
        public ArchiveTreeDigestBuilder(string scratchDirectory) { scratch = scratchDirectory; }
        public void Add(string path, string json)
        {
            if (disposed || finished || String.IsNullOrEmpty(path) || String.IsNullOrEmpty(json) || count == Int64.MaxValue)
                throw InvalidTree();
            int pathSize = encoding.GetByteCount(path);
            byte[] bytes = encoding.GetBytes(json);
            if ((long)pathSize + bytes.Length > 262144) { Array.Clear(bytes, 0, bytes.Length); throw InvalidTree(); }
            bool retained = false;
            try {
                long size = pathSize + bytes.Length + 8L;
                if (buffer.Count >= 8192 || bufferedBytes + size > 8388608) FlushBuffer();
                if (buffer.ContainsKey(path)) throw InvalidTree();
                buffer.Add(path, bytes); retained = true;
                bufferedBytes += size; count++;
            } finally { if (!retained) Array.Clear(bytes, 0, bytes.Length); }
        }
        private Run CreateRun()
        {
            string name = Path.Combine(scratch, "tree-digest-" + Guid.NewGuid().ToString("N") + ".tmp");
            var stream = new FileStream(name, FileMode.CreateNew, FileAccess.ReadWrite, FileShare.None,
                8192, FileOptions.SequentialScan | FileOptions.DeleteOnClose);
            try {
                var run = new Run(stream, value => active.Remove(value));
                active.Add(run);
                return run;
            } catch { stream.Dispose(); throw; }
        }
        private void WriteRecord(BinaryWriter writer, string path, byte[] json)
        {
            byte[] key = encoding.GetBytes(path);
            try { writer.Write(key.Length); writer.Write(key); writer.Write(json.Length); writer.Write(json); }
            finally { Array.Clear(key, 0, key.Length); }
        }
        private void FlushBuffer()
        {
            if (buffer.Count == 0) return;
            Run result = CreateRun();
            bool retained = false;
            try
            {
                using (var writer = new BinaryWriter(result.Stream, encoding, true))
                {
                    foreach (var entry in buffer) WriteRecord(writer, entry.Key, entry.Value);
                    writer.Flush();
                }
                result.Stream.Position = 0;
                Retain(result, 0);
                retained = true;
                foreach (byte[] bytes in buffer.Values) Array.Clear(bytes, 0, bytes.Length);
                buffer.Clear(); bufferedBytes = 0;
            }
            finally { if (!retained) result.Dispose(); }
        }
        private void Retain(Run run, int level)
        {
            while (levels.Count <= level) levels.Add(new List<Run>());
            levels[level].Add(run);
            if (levels[level].Count == 32)
            {
                Run merged = Merge(levels[level]);
                levels[level].Clear();
                Retain(merged, level + 1);
            }
        }
        private Run Merge(List<Run> inputs)
        {
            Run result = CreateRun();
            bool retained = false;
            try
            {
                using (var writer = new BinaryWriter(result.Stream, encoding, true))
                {
                    foreach (Run input in inputs) input.Reset();
                    string previous = null;
                    while (true)
                    {
                        Run smallest = null;
                        foreach (Run input in inputs)
                            if (input.Key != null && (smallest == null || StringComparer.Ordinal.Compare(input.Key, smallest.Key) < 0))
                                smallest = input;
                        if (smallest == null) break;
                        if (previous != null && StringComparer.Ordinal.Compare(previous, smallest.Key) >= 0) throw InvalidTree();
                        WriteRecord(writer, smallest.Key, smallest.Json);
                        previous = smallest.Key;
                        smallest.Advance();
                    }
                    writer.Flush();
                }
                result.Stream.Position = 0;
                foreach (Run input in inputs) input.Dispose();
                retained = true;
                return result;
            }
            finally { if (!retained) result.Dispose(); }
        }
        public string Finish()
        {
            if (disposed || finished) throw InvalidTree();
            FlushBuffer();
            // 每次最多32路；逐层剩余段不展开为全部文件列表。
            var pending = new List<Run>();
            foreach (List<Run> level in levels)
            {
                foreach (Run run in level)
                {
                    pending.Add(run);
                    if (pending.Count == 32)
                    {
                        Run merged = Merge(pending); pending.Clear(); pending.Add(merged);
                    }
                }
            }
            Run final = null;
            try
            {
                if (pending.Count != 0) final = Merge(pending);
                using (var sha = SHA256.Create())
                {
                    byte[] token = new byte[] { (byte)'[' };
                    sha.TransformBlock(token, 0, 1, token, 0);
                    long readCount = 0;
                    if (final != null)
                    {
                        final.Reset();
                        while (final.Key != null)
                        {
                            if (readCount != 0) { token[0] = (byte)','; sha.TransformBlock(token, 0, 1, token, 0); }
                            sha.TransformBlock(final.Json, 0, final.Json.Length, final.Json, 0);
                            readCount++;
                            final.Advance();
                        }
                    }
                    if (readCount != count) throw InvalidTree();
                    token[0] = (byte)']'; sha.TransformFinalBlock(token, 0, 1);
                    finished = true;
                    return BitConverter.ToString(sha.Hash).Replace("-", "").ToLowerInvariant();
                }
            }
            finally
            {
                try { if (final != null) final.Dispose(); }
                finally { foreach (Run run in pending) run.Dispose(); }
            }
        }
        public void Dispose()
        {
            if (disposed) return;
            disposed = true;
            bool failed = false;
            foreach (Run run in new List<Run>(active)) { try { run.Dispose(); } catch { failed = true; } }
            foreach (byte[] bytes in buffer.Values) Array.Clear(bytes, 0, bytes.Length);
            buffer.Clear(); levels.Clear();
            if (failed) throw InvalidTree();
        }
        private sealed class Run : IDisposable
        {
            internal readonly FileStream Stream;
            private readonly BinaryReader reader;
            private readonly UTF8Encoding utf8 = new UTF8Encoding(false, true);
            internal string Key;
            internal byte[] Json;
            private string previous;
            private bool closed;
            private readonly Action<Run> onClosed;
            internal Run(FileStream stream, Action<Run> callback) { Stream = stream; reader = new BinaryReader(stream, utf8, true); onClosed = callback; }
            internal void Reset() { Stream.Position = 0; previous = null; Advance(); }
            private byte[] ReadBoundedBytes(int length)
            {
                if (length <= 0 || length > 262144 || length > Stream.Length - Stream.Position) throw InvalidTree();
                byte[] bytes = reader.ReadBytes(length);
                if (bytes.Length != length) { Array.Clear(bytes, 0, bytes.Length); throw InvalidTree(); }
                return bytes;
            }
            internal void Advance()
            {
                if (Json != null) { Array.Clear(Json, 0, Json.Length); Json = null; }
                Key = null;
                if (Stream.Position == Stream.Length) return;
                if (Stream.Length - Stream.Position < 8) throw InvalidTree();
                byte[] key = ReadBoundedBytes(reader.ReadInt32());
                try { Key = utf8.GetString(key); }
                finally { Array.Clear(key, 0, key.Length); }
                Json = ReadBoundedBytes(reader.ReadInt32());
                if (utf8.GetByteCount(Key) + (long)Json.Length > 262144 ||
                    previous != null && StringComparer.Ordinal.Compare(previous, Key) >= 0) throw InvalidTree();
                previous = Key;
            }
            public void Dispose()
            {
                if (closed) return;
                closed = true;
                try { if (Json != null) Array.Clear(Json, 0, Json.Length); reader.Dispose(); }
                finally { try { Stream.Dispose(); } finally { onClosed(this); } }
            }
        }
    }

    // Q-316：清单按发布文件预算读取，不套小JSON限额。
    public sealed class ChecksumLineReader : IDisposable
    {
        private readonly FileStream file;
        private readonly StreamReader reader;
        private readonly long length;
        private bool first = true;
        private bool complete;
        public ChecksumLineReader(string path)
        {
            file = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read);
            try {
                length = file.Length;
                if (length < 0 || length > 1073741824) throw Invalid();
                reader = new StreamReader(file, new UTF8Encoding(false, true), false, 8192, true);
            } catch { file.Dispose(); throw; }
        }
        private static Exception Invalid() { return new InvalidDataException("发布摘要清单编码、行长或读取快照无效。"); }
        private int ReadCharacter()
        {
            int value = reader.Read();
            if (file.Position > length) throw Invalid();
            if (first) { first = false; if (value == 0xFEFF) return ReadCharacter(); }
            if (value == 0) throw Invalid();
            if (value == -1) {
                if (file.Position != length || file.Length != length) throw Invalid();
                complete = true;
            }
            return value;
        }
        public string ReadLine()
        {
            if (complete) return null;
            var line = new StringBuilder();
            while (true) {
                int value = ReadCharacter();
                if (value == -1) return line.Length == 0 ? null : line.ToString();
                if (value == '\n') return line.ToString();
                if (value == '\r') { if (ReadCharacter() != '\n') throw Invalid(); return line.ToString(); }
                if (line.Length >= 32833) throw Invalid();
                line.Append((char)value);
            }
        }
        public void Dispose() { try { reader.Dispose(); } finally { file.Dispose(); } }
    }

    public sealed class PgBackupManifestSnapshot
    {
        public string SystemIdentifier { get; internal set; }
        public string Timeline { get; internal set; }
        public string Sha256 { get; internal set; }
        public long Length { get; internal set; }
    }

    // 规格：08 / Q-303；只解析PG18清单身份，不替代pg_verifybackup。
    public static class PgBackupManifestReader
    {
        private static readonly Regex PositiveInteger = new Regex(@"\A[1-9][0-9]*\z", RegexOptions.CultureInvariant);
        private static readonly Regex JsonNumber = new Regex(@"\A-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?\z", RegexOptions.CultureInvariant);
        private static readonly Regex Lsn = new Regex(@"\A[0-9A-Fa-f]{1,8}/[0-9A-Fa-f]{1,8}\z", RegexOptions.CultureInvariant);
        private static readonly Regex Checksum = new Regex(@"\A[a-f0-9]{64}\z", RegexOptions.CultureInvariant);

        public static PgBackupManifestSnapshot Read(string path)
        {
            using (var file = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read))
            {
                long initialLength = file.Length;
                if (initialLength <= 0) throw Invalid();
                using (var input = new ManifestHashStream(file))
                using (var reader = new StreamReader(input, new UTF8Encoding(false, true), false, 4096, true))
                {
                    var snapshot = new ManifestParser(reader).Read();
                    // Q-418：短缓冲Peek可返回EOF而未触发底层零字节读取。
                    // 显式确认实际EOF；额外字节仍失败，长度/位置快照仍保留。
                    if (input.Read(new byte[1], 0, 1) != 0) throw Invalid();
                    snapshot.Sha256 = input.Finish();
                    if (input.BytesRead != initialLength || file.Length != initialLength || file.Position != initialLength)
                        throw Invalid();
                    snapshot.Length = input.BytesRead;
                    return snapshot;
                }
            }
        }

        // Q-306：仅小型运维JSON；PG完整清单仍走原专用Read模式。
        public static void ValidateMetadataObject(string text)
        {
            if (text == null || text.Length == 0 || text.Length > 1048576) throw Invalid();
            using (var reader = new StringReader(text))
                new ManifestParser(reader, true).ReadMetadataObject();
        }
        // Q-308：仅对象数组；根形状在反序列化前确定，空数组合法。
        public static void ValidateMetadataObjectArray(string text)
        {
            if (text == null || text.Length == 0 || text.Length > 1048576) throw Invalid();
            using (var reader = new StringReader(text))
                new ManifestParser(reader, true).ReadMetadataObjectArray();
        }
        // Q-309：仅固定psql小JSON查询；不用于备份、迁移执行或交互口令。
        public static string ReadNativeQuery(string executable, string[] arguments, int maximumBytes)
        {
            return ReadNativeQuery(executable, arguments, maximumBytes, false);
        }
        public static string ReadNativeQuery(string executable, string[] arguments, int maximumBytes, bool walReadOnly)
        {
            if (String.IsNullOrWhiteSpace(executable) || arguments == null ||
                maximumBytes < 1 || maximumBytes > 1048576) throw InvalidQuery();
            var command = new StringBuilder();
            foreach (string argument in arguments)
            {
                if (argument == null || argument.IndexOf('\0') >= 0) throw InvalidQuery();
                if (command.Length != 0) command.Append(' ');
                command.Append(QuoteWindowsArgument(argument));
            }
            var start = new ProcessStartInfo(executable, command.ToString());
            start.UseShellExecute = false;
            start.CreateNoWindow = true;
            start.RedirectStandardOutput = true;
            start.RedirectStandardError = true;
            start.RedirectStandardInput = true;
            // Q-368：父进程注入不传入固定查询；WAL保护明确只施加在子进程。
            if (!String.Equals(Path.GetFileName(executable), "psql.exe", StringComparison.OrdinalIgnoreCase)) throw InvalidQuery();
            string pgpass = Environment.GetEnvironmentVariable("PGPASSFILE");
            if (String.IsNullOrWhiteSpace(pgpass) || !Path.IsPathRooted(pgpass) ||
                pgpass.IndexOfAny(new[] { '\0', '\r', '\n' }) >= 0) throw InvalidQuery();
            start.WorkingDirectory = Path.GetDirectoryName(Path.GetFullPath(executable));
            start.EnvironmentVariables.Clear();
            string systemDirectory = Environment.SystemDirectory;
            string windowsDirectory = Directory.GetParent(systemDirectory).FullName;
            start.EnvironmentVariables["SystemRoot"] = windowsDirectory;
            start.EnvironmentVariables["WINDIR"] = windowsDirectory;
            start.EnvironmentVariables["PATH"] = start.WorkingDirectory + ";" + systemDirectory;
            start.EnvironmentVariables["PGCLIENTENCODING"] = "UTF8";
            start.EnvironmentVariables["PGPASSFILE"] = Path.GetFullPath(pgpass);
            if (walReadOnly)
            {
                start.EnvironmentVariables["PGOPTIONS"] = "-c statement_timeout=10000 -c default_transaction_read_only=on";
                start.EnvironmentVariables["PGCONNECT_TIMEOUT"] = "10";
            }
            var timer = Stopwatch.StartNew();
            using (var process = new Process())
            using (var output = new MemoryStream())
            {
                Task stdout = null;
                Task stderr = null;
                bool started = false;
                bool success = false;
                try
                {
                    process.StartInfo = start;
                    if (!process.Start()) throw InvalidQuery();
                    started = true;
                    process.StandardInput.Close();
                    stdout = Task.Factory.StartNew(() => ReadQueryStream(process.StandardOutput.BaseStream,
                        output, maximumBytes), CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
                    stderr = Task.Factory.StartNew(() => ReadQueryStream(process.StandardError.BaseStream,
                        null, 65536), CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
                    while (!process.WaitForExit(50))
                    {
                        if (timer.ElapsedMilliseconds >= 30000 || stdout.IsFaulted || stderr.IsFaulted)
                            throw InvalidQuery();
                    }
                    if (timer.ElapsedMilliseconds >= 30000) throw InvalidQuery();
                    int remaining = (int)Math.Max(0, 30000 - timer.ElapsedMilliseconds);
                    if (!Task.WaitAll(new[] { stdout, stderr }, remaining) || process.ExitCode != 0)
                        throw InvalidQuery();
                    if (timer.ElapsedMilliseconds >= 30000) throw InvalidQuery();
                    string result = new UTF8Encoding(false, true).GetString(output.GetBuffer(), 0, (int)output.Length);
                    success = true;
                    return result;
                }
                catch { throw InvalidQuery(); }
                finally
                {
                    if (started && !success)
                    {
                        // 任一流失败即停止本次进程，不在其继续产出时回落整体捕获。
                        try { if (!process.HasExited) process.Kill(); } catch { }
                        try { process.StandardOutput.Close(); } catch { }
                        try { process.StandardError.Close(); } catch { }
                        try { process.WaitForExit(1000); } catch { }
                        try
                        {
                            if (stdout != null && stderr != null) Task.WaitAll(new[] { stdout, stderr }, 1000);
                            else if (stdout != null) stdout.Wait(1000);
                        }
                        catch { }
                    }
                    // 防止异常任务尚未退出时继续写入已清理内存。
                    lock (output)
                    {
                        Array.Clear(output.GetBuffer(), 0, output.GetBuffer().Length);
                        output.Dispose();
                    }
                }
            }
        }

        // Q-313/Q-314：协议分开，执行器共用；不收集无界诊断。
        public static void RunSilentTool(ProcessStartInfo start, byte[] input)
        {
            RunProtectedTool(start, input, 0, 30000, null);
        }
        public static void RunInitialAdministratorTool(ProcessStartInfo start, byte[] input)
        {
            RunProtectedTool(start, input, 4096, 900000,
                "INITIAL_ADMINISTRATOR_CREATED_PASSWORD_CHANGE_REQUIRED");
        }
        private static void RunProtectedTool(ProcessStartInfo start, byte[] input, int maximumOutput,
            int timeoutMilliseconds, string expectedReceipt)
        {
            if (start == null || input == null || input.Length == 0 || input.Length > 16384 ||
                start.UseShellExecute || !start.CreateNoWindow || !start.RedirectStandardInput ||
                !start.RedirectStandardOutput || !start.RedirectStandardError)
                throw new InvalidDataException("受保护初始化工具参数无效。");
            byte[] secret = (byte[])input.Clone();
            var timer = Stopwatch.StartNew();
            using (var process = new Process())
            using (var output = new MemoryStream())
            {
                Task writer = null, stdout = null, stderr = null;
                bool started = false, success = false;
                try
                {
                    process.StartInfo = start;
                    if (!process.Start()) throw InvalidQuery();
                    started = true;
                    stdout = Task.Factory.StartNew(() => ReadQueryStream(process.StandardOutput.BaseStream, output, maximumOutput),
                        CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
                    stderr = Task.Factory.StartNew(() => ReadQueryStream(process.StandardError.BaseStream, null, 0),
                        CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
                    writer = Task.Factory.StartNew(() => {
                        Stream stream = process.StandardInput.BaseStream;
                        try { stream.Write(secret, 0, secret.Length); stream.Flush(); }
                        finally { stream.Close(); }
                    }, CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
                    while (!process.WaitForExit(50))
                        if (timer.ElapsedMilliseconds >= timeoutMilliseconds || writer.IsFaulted || stdout.IsFaulted || stderr.IsFaulted)
                            throw InvalidQuery();
                    if (timer.ElapsedMilliseconds >= timeoutMilliseconds) throw InvalidQuery();
                    int remaining = (int)Math.Max(0, timeoutMilliseconds - timer.ElapsedMilliseconds);
                    if (!Task.WaitAll(new[] { writer, stdout, stderr }, remaining) || process.ExitCode != 0 ||
                        timer.ElapsedMilliseconds >= timeoutMilliseconds) throw InvalidQuery();
                    if (expectedReceipt != null)
                    {
                        string receipt = new UTF8Encoding(false, true).GetString(output.GetBuffer(), 0, (int)output.Length);
                        if (!String.Equals(receipt.Trim(), expectedReceipt, StringComparison.Ordinal)) throw InvalidQuery();
                    }
                    success = true;
                }
                catch { throw new InvalidDataException("受保护初始化工具失败、超时或回执无效，保留现场。"); }
                finally
                {
                    if (started && !success)
                    {
                        try { if (!process.HasExited) process.Kill(); } catch { }
                        try { process.StandardInput.Close(); } catch { }
                        try { process.StandardOutput.Close(); } catch { }
                        try { process.StandardError.Close(); } catch { }
                        try { process.WaitForExit(1000); } catch { }
                        var tasks = new List<Task>();
                        if (writer != null) tasks.Add(writer);
                        if (stdout != null) tasks.Add(stdout);
                        if (stderr != null) tasks.Add(stderr);
                        try { if (tasks.Count != 0) Task.WaitAll(tasks.ToArray(), 1000); } catch { }
                    }
                    try { Array.Clear(secret, 0, secret.Length); }
                    finally
                    {
                        lock (output)
                        {
                            Array.Clear(output.GetBuffer(), 0, output.GetBuffer().Length);
                            output.Dispose();
                        }
                    }
                }
            }
        }

        // Q-357：固定Robocopy真实进程；备份任务已有两小时上限，输出只丢弃不累积。
        public static int RunRobocopy(string executable, string[] arguments)
        {
            if (String.IsNullOrWhiteSpace(executable) || arguments == null ||
                !String.Equals(Path.GetFullPath(executable), Path.Combine(Environment.SystemDirectory, "robocopy.exe"), StringComparison.OrdinalIgnoreCase))
                throw new InvalidOperationException("Robocopy程序路径无效。");
            return RunBackupProcess(executable, arguments, false, 7200000);
        }

        // Q-358：只允许三种已由调用者核版本/身份的PG长任务工具，不执行pg_ctl或任意程序。
        public static int RunPostgresBackupTool(string executable, string[] arguments)
        {
            if (String.IsNullOrWhiteSpace(executable) || arguments == null)
                throw new InvalidOperationException("PG备份工具无效。");
            string name = Path.GetFileName(executable);
            if (!String.Equals(name, "pg_basebackup.exe", StringComparison.OrdinalIgnoreCase) &&
                !String.Equals(name, "pg_verifybackup.exe", StringComparison.OrdinalIgnoreCase) &&
                !String.Equals(name, "pg_combinebackup.exe", StringComparison.OrdinalIgnoreCase))
                throw new InvalidOperationException("PG备份工具不在固定清单内。");
            return RunBackupProcess(executable, arguments, true, 7200000);
        }

        // Q-359：隔离实例控制使用专用入口；不继承凭据，不接受其他程序。
        public static int RunPostgresControl(string executable, string[] arguments)
        {
            if (String.IsNullOrWhiteSpace(executable) || arguments == null ||
                !String.Equals(Path.GetFileName(executable), "pg_ctl.exe", StringComparison.OrdinalIgnoreCase))
                throw new InvalidOperationException("隔离PG控制工具无效。");
            return RunBackupProcess(executable, arguments, true, 7200000);
        }

        // Q-385：只固定Caddy validate动作；不启动监听，不回显材料错误。
        public static int RunHostMonitorCaddyValidate(string executable, string configuration, string runtimeDirectory)
        {
            if (String.IsNullOrWhiteSpace(executable) || !Path.IsPathRooted(executable) ||
                !String.Equals(Path.GetFileName(executable), "caddy.exe", StringComparison.OrdinalIgnoreCase) ||
                String.IsNullOrWhiteSpace(configuration) || !Path.IsPathRooted(configuration) ||
                !String.Equals(Path.GetFileName(configuration), "host-monitor.Caddyfile", StringComparison.Ordinal))
                throw new InvalidOperationException("主机监测配置检查目标无效。");
            string parent = Path.GetDirectoryName(Path.GetFullPath(configuration));
            if (String.IsNullOrWhiteSpace(runtimeDirectory) || !Path.IsPathRooted(runtimeDirectory) ||
                !String.Equals(Path.GetDirectoryName(Path.GetFullPath(executable)), parent, StringComparison.OrdinalIgnoreCase) ||
                !String.Equals(Path.GetFullPath(runtimeDirectory), Path.Combine(parent, "runtime"), StringComparison.OrdinalIgnoreCase))
                throw new InvalidOperationException("主机监测配置检查隔离目录无效。");
            return RunBackupProcess(executable, new[] { "validate", "--config", Path.GetFullPath(configuration), "--adapter", "caddyfile" }, false, 30000, null, Path.GetFullPath(runtimeDirectory));
        }

        // Q-363：注册只有固定包装程序和install动作；材料与身份仍须由安装者证明。
        public static int RunWinSwInstall(string executable, string serviceName)
        {
            string expected;
            if (String.Equals(serviceName, "EAM-Server", StringComparison.Ordinal)) expected = "eam-service.exe";
            else if (String.Equals(serviceName, "Caddy", StringComparison.Ordinal)) expected = "caddy-service.exe";
            else if (String.Equals(serviceName, "EAM-HostMonitor", StringComparison.Ordinal)) expected = "host-monitor-service.exe";
            else throw new InvalidOperationException("服务注册目标无效。");
            if (String.IsNullOrWhiteSpace(executable) ||
                !String.Equals(Path.GetFileName(executable), expected, StringComparison.OrdinalIgnoreCase))
                throw new InvalidOperationException("服务包装程序名称无效。");
            return RunBackupProcess(executable, new[] { "install" }, true, 30000);
        }

        [System.Runtime.InteropServices.DllImport("kernel32.dll", SetLastError = true)]
        private static extern IntPtr GetStdHandle(int standardHandle);
        [System.Runtime.InteropServices.DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool GetConsoleMode(IntPtr handle, out uint mode);
        public static void AssertInitializationConsole()
        {
            foreach (int kind in new[] { -10, -11, -12 })
            {
                uint mode; IntPtr handle = GetStdHandle(kind);
                if (handle == IntPtr.Zero || handle == new IntPtr(-1) || !GetConsoleMode(handle, out mode))
                    throw new InvalidOperationException("初始化口令必须在真实未重定向的Windows控制台交互。");
            }
        }
        private static List<string> InitializationArguments(string executable, string bootstrapRole, string pgpass)
        {
            if (String.IsNullOrWhiteSpace(executable) ||
                !String.Equals(Path.GetFileName(executable), "psql.exe", StringComparison.OrdinalIgnoreCase) ||
                bootstrapRole == null || !Regex.IsMatch(bootstrapRole, @"\A[A-Za-z_][A-Za-z0-9_]{0,62}\z") ||
                String.IsNullOrWhiteSpace(pgpass) || !Path.IsPathRooted(pgpass) ||
                pgpass.IndexOfAny(new[] { '\0', '\r', '\n' }) >= 0)
                throw new InvalidOperationException("初始化工具、身份或已核凭据路径无效。");
            return new List<string> { "-X", "-w", "-h", "127.0.0.1", "-p", "5432", "-U", bootstrapRole,
                "-d", "postgres", "-t", "-A", "-v", "ON_ERROR_STOP=1" };
        }
        public static int RunPsqlInitialization(string executable, string bootstrapRole, string pgpass, string sqlPath)
        {
            var arguments = InitializationArguments(executable, bootstrapRole, pgpass);
            if (String.IsNullOrWhiteSpace(sqlPath) || !Path.IsPathRooted(sqlPath) ||
                !String.Equals(Path.GetFileName(sqlPath), "initialize-eam.sql", StringComparison.Ordinal))
                throw new InvalidOperationException("初始化必须使用已核固定DDL。");
            arguments.Add("-f"); arguments.Add(sqlPath);
            return RunBackupProcess(executable, arguments.ToArray(), true, 900000, Path.GetFullPath(pgpass));
        }
        public static int RunPsqlPassword(string executable, string bootstrapRole, string pgpass, string role)
        {
            var arguments = InitializationArguments(executable, bootstrapRole, pgpass);
            if (role != "eam_owner" && role != "eam_app" && role != "eam_report_ro" && role != "eam_backup" && role != "eam_restore_verify_ro")
                throw new InvalidOperationException("初始化口令目标不在固定清单内。");
            AssertInitializationConsole();
            arguments.Add("-c"); arguments.Add("\\password " + role);
            var command = new StringBuilder();
            foreach (string argument in arguments) { if (command.Length != 0) command.Append(' '); command.Append(QuoteWindowsArgument(argument)); }
            var start = new ProcessStartInfo(executable, command.ToString());
            start.UseShellExecute = false; start.CreateNoWindow = false;
            // Q-367：不重定向、不读取口令；psql自身在已有控制台管理保护提示。
            start.WorkingDirectory = Path.GetDirectoryName(Path.GetFullPath(executable));
            start.EnvironmentVariables.Clear();
            string systemDirectory = Environment.SystemDirectory;
            string windowsDirectory = Directory.GetParent(systemDirectory).FullName;
            start.EnvironmentVariables["SystemRoot"] = windowsDirectory;
            start.EnvironmentVariables["WINDIR"] = windowsDirectory;
            start.EnvironmentVariables["PATH"] = start.WorkingDirectory + ";" + systemDirectory;
            start.EnvironmentVariables["PGPASSFILE"] = Path.GetFullPath(pgpass);
            var timer = Stopwatch.StartNew();
            using (var process = new Process())
            {
                bool started = false, success = false;
                try
                {
                    process.StartInfo = start;
                    if (!process.Start()) throw new InvalidOperationException("保护口令工具未能启动。");
                    started = true;
                    while (!process.WaitForExit(50))
                        if (timer.ElapsedMilliseconds >= 900000) throw new InvalidOperationException("保护口令交互超时。");
                    if (timer.ElapsedMilliseconds >= 900000 || process.ExitCode != 0)
                        throw new InvalidOperationException("保护口令交互未完成。");
                    success = true; return process.ExitCode;
                }
                finally
                {
                    if (started && !success)
                    {
                        try { if (!process.HasExited) process.Kill(); } catch { }
                        try { process.WaitForExit(5000); } catch { }
                    }
                }
            }
        }

        private static int RunBackupProcess(string executable, string[] arguments, bool postgresTool, int maximumMilliseconds, string explicitPgpass = null, string explicitWorkDirectory = null)
        {
            string systemDirectory = Environment.SystemDirectory;
            var command = new StringBuilder();
            foreach (string argument in arguments)
            {
                if (argument == null || argument.IndexOf('\0') >= 0 || argument.IndexOf('\r') >= 0 || argument.IndexOf('\n') >= 0)
                    throw new InvalidOperationException("备份工具参数无效。");
                if (command.Length != 0) command.Append(' ');
                command.Append(QuoteWindowsArgument(argument));
            }
            var start = new ProcessStartInfo(executable, command.ToString());
            start.UseShellExecute = false; start.CreateNoWindow = true;
            start.RedirectStandardInput = true; start.RedirectStandardOutput = true; start.RedirectStandardError = true;
            start.WorkingDirectory = explicitWorkDirectory ?? (postgresTool ? Path.GetDirectoryName(Path.GetFullPath(executable)) : systemDirectory);
            start.EnvironmentVariables.Clear();
            string windowsDirectory = Directory.GetParent(systemDirectory).FullName;
            start.EnvironmentVariables["SystemRoot"] = windowsDirectory;
            start.EnvironmentVariables["WINDIR"] = windowsDirectory;
            start.EnvironmentVariables["PATH"] = postgresTool ? start.WorkingDirectory + ";" + systemDirectory : systemDirectory;
            if (postgresTool && String.Equals(Path.GetFileName(executable), "pg_basebackup.exe", StringComparison.OrdinalIgnoreCase))
            {
                string pgpass = Environment.GetEnvironmentVariable("PGPASSFILE");
                if (String.IsNullOrWhiteSpace(pgpass)) throw new InvalidOperationException("缺少已核PG凭据路径。");
                start.EnvironmentVariables["PGPASSFILE"] = pgpass;
            }
            if (explicitPgpass != null) start.EnvironmentVariables["PGPASSFILE"] = explicitPgpass;
            if (explicitWorkDirectory != null) {
                start.EnvironmentVariables["APPDATA"] = explicitWorkDirectory;
                start.EnvironmentVariables["LOCALAPPDATA"] = explicitWorkDirectory;
            }
            var timer = Stopwatch.StartNew();
            using (var process = new Process())
            {
                Task stdout = null, stderr = null;
                bool started = false, success = false;
                try
                {
                    process.StartInfo = start;
                    if (!process.Start()) throw new InvalidOperationException("备份工具未能启动。");
                    started = true;
                    process.StandardInput.Close();
                    stdout = Task.Factory.StartNew(() => DiscardBackupProcessStream(process.StandardOutput.BaseStream),
                        CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
                    stderr = Task.Factory.StartNew(() => DiscardBackupProcessStream(process.StandardError.BaseStream),
                        CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
                    while (!process.WaitForExit(50))
                        if (timer.ElapsedMilliseconds >= maximumMilliseconds || stdout.IsFaulted || stderr.IsFaulted)
                            throw new InvalidOperationException("备份工具超时或输出读取失败。");
                    int remaining = (int)Math.Max(0, maximumMilliseconds - timer.ElapsedMilliseconds);
                    if (timer.ElapsedMilliseconds >= maximumMilliseconds || !Task.WaitAll(new[] { stdout, stderr }, remaining) ||
                        timer.ElapsedMilliseconds >= maximumMilliseconds || (postgresTool ? process.ExitCode != 0 : process.ExitCode < 0 || process.ExitCode >= 8))
                        throw new InvalidOperationException("备份工具执行失败。");
                    success = true;
                    return process.ExitCode;
                }
                finally
                {
                    if (started && !success)
                    {
                        try { if (!process.HasExited) process.Kill(); } catch { }
                        try { process.WaitForExit(5000); } catch { }
                        try { if (stdout != null && stderr != null) Task.WaitAll(new[] { stdout, stderr }, 2000); } catch { }
                    }
                }
            }
        }

        private static void DiscardBackupProcessStream(Stream stream)
        {
            byte[] buffer = new byte[8192];
            try { while (stream.Read(buffer, 0, buffer.Length) != 0) { } }
            finally { Array.Clear(buffer, 0, buffer.Length); }
        }
        // Q-315：固定版本参数，Java旧协议允许stderr；不继承注入/凭据环境。
        public static string ReadNativeVersion(string executable, string argument, bool allowStandardError)
        {
            if (String.IsNullOrWhiteSpace(executable) ||
                argument != "-version" && argument != "--version" && argument != "version" ||
                allowStandardError && argument != "-version") throw InvalidQuery();
            var start = new ProcessStartInfo(executable, argument);
            start.UseShellExecute = false; start.CreateNoWindow = true;
            start.RedirectStandardInput = true; start.RedirectStandardOutput = true; start.RedirectStandardError = true;
            start.WorkingDirectory = Path.GetDirectoryName(executable);
            start.EnvironmentVariables.Clear();
            start.EnvironmentVariables["SystemRoot"] = "C:\\Windows";
            start.EnvironmentVariables["WINDIR"] = "C:\\Windows";
            start.EnvironmentVariables["PATH"] = "C:\\Windows\\System32";
            var timer = Stopwatch.StartNew();
            using (var process = new Process())
            using (var output = new MemoryStream())
            using (var errors = new MemoryStream())
            {
                Task stdout = null, stderr = null;
                bool started = false, success = false;
                try
                {
                    process.StartInfo = start;
                    if (!process.Start()) throw InvalidQuery();
                    started = true; process.StandardInput.Close();
                    stdout = Task.Factory.StartNew(() => ReadQueryStream(process.StandardOutput.BaseStream, output, 4096),
                        CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
                    stderr = Task.Factory.StartNew(() => ReadQueryStream(process.StandardError.BaseStream, errors,
                        allowStandardError ? 4096 : 0), CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
                    while (!process.WaitForExit(50))
                        if (timer.ElapsedMilliseconds >= 30000 || stdout.IsFaulted || stderr.IsFaulted) throw InvalidQuery();
                    if (timer.ElapsedMilliseconds >= 30000) throw InvalidQuery();
                    int remaining = (int)Math.Max(0, 30000 - timer.ElapsedMilliseconds);
                    if (!Task.WaitAll(new[] { stdout, stderr }, remaining) || process.ExitCode != 0 ||
                        timer.ElapsedMilliseconds >= 30000) throw InvalidQuery();
                    var utf8 = new UTF8Encoding(false, true);
                    string result = utf8.GetString(output.GetBuffer(), 0, (int)output.Length);
                    if (allowStandardError) result += "\n" + utf8.GetString(errors.GetBuffer(), 0, (int)errors.Length);
                    success = true;
                    return result;
                }
                catch { throw new InvalidDataException("工具版本读取失败、超时或输出无效，拒绝当次操作。"); }
                finally
                {
                    if (started && !success)
                    {
                        try { if (!process.HasExited) process.Kill(); } catch { }
                        try { process.StandardInput.Close(); } catch { }
                        try { process.StandardOutput.Close(); } catch { }
                        try { process.StandardError.Close(); } catch { }
                        try { process.WaitForExit(1000); } catch { }
                        var tasks = new List<Task>();
                        if (stdout != null) tasks.Add(stdout); if (stderr != null) tasks.Add(stderr);
                        try { if (tasks.Count != 0) Task.WaitAll(tasks.ToArray(), 1000); } catch { }
                    }
                    try { lock (output) { Array.Clear(output.GetBuffer(), 0, output.GetBuffer().Length); output.Dispose(); } }
                    finally { lock (errors) { Array.Clear(errors.GetBuffer(), 0, errors.GetBuffer().Length); errors.Dispose(); } }
                }
            }
        }

        private static void ReadQueryStream(Stream stream, MemoryStream output, int maximumBytes)
        {
            var buffer = new byte[8192];
            int total = 0;
            try
            {
                int count;
                while ((count = stream.Read(buffer, 0, buffer.Length)) > 0)
                {
                    if (count > maximumBytes - total) throw InvalidQuery();
                    total += count;
                    if (output != null)
                    {
                        lock (output) { output.Write(buffer, 0, count); }
                    }
                }
            }
            finally { Array.Clear(buffer, 0, buffer.Length); }
        }

        private static string QuoteWindowsArgument(string argument)
        {
            var result = new StringBuilder();
            result.Append('"');
            int slashes = 0;
            foreach (char value in argument)
            {
                if (value == '\\') { slashes++; continue; }
                if (value == '"') result.Append('\\', slashes * 2 + 1);
                else result.Append('\\', slashes);
                result.Append(value);
                slashes = 0;
            }
            result.Append('\\', slashes * 2);
            result.Append('"');
            return result.ToString();
        }

        private static InvalidDataException InvalidQuery()
        {
            return new InvalidDataException("固定数据库查询失败或响应超过技术边界，拒绝当次操作。");
        }
        private static InvalidDataException Invalid()
        {
            return new InvalidDataException("PostgreSQL备份清单格式、身份或读取快照无效，拒绝使用恢复链。");
        }

        // 前向解析；不构造Files数组、文件对象或完整JSON文本。
        private sealed class ManifestParser
        {
            private readonly TextReader reader;
            private readonly bool metadataMode;
            private int metadataNodes;
            internal ManifestParser(TextReader reader) : this(reader, false) { }
            internal ManifestParser(TextReader reader, bool metadataMode)
            {
                this.reader = reader;
                this.metadataMode = metadataMode;
            }
            internal void ReadMetadataObject()
            {
                if (!metadataMode || Peek() != '{') throw Invalid();
                SkipValue(1);
                if (Peek() != -1) throw Invalid();
            }

            internal void ReadMetadataObjectArray()
            {
                if (!metadataMode) throw Invalid();
                Expect('[');
                metadataNodes = 1;
                if (!Take(']'))
                {
                    while (true)
                    {
                        if (Peek() != '{') throw Invalid();
                        SkipValue(2);
                        if (Take(']')) break;
                        Expect(',');
                    }
                }
                if (Peek() != -1) throw Invalid();
            }
            internal PgBackupManifestSnapshot Read()
            {
                var result = new PgBackupManifestSnapshot();
                var seen = new HashSet<string>(StringComparer.Ordinal);
                bool checksumRead = false;
                Expect('{');
                if (Peek() == '}') throw Invalid();
                while (true)
                {
                    if (checksumRead) throw Invalid();
                    string name = ReadString(true, 256);
                    if (!seen.Add(name)) throw Invalid();
                    Expect(':');
                    switch (name)
                    {
                        case "PostgreSQL-Backup-Manifest-Version":
                            if (ReadNumber() != "2") throw Invalid();
                            break;
                        case "System-Identifier":
                            result.SystemIdentifier = ReadNumber();
                            ulong identifier;
                            if (result.SystemIdentifier.Length > 20 || !PositiveInteger.IsMatch(result.SystemIdentifier) ||
                                !ulong.TryParse(result.SystemIdentifier, NumberStyles.None, CultureInfo.InvariantCulture, out identifier))
                                throw Invalid();
                            break;
                        case "Files":
                            ReadFiles();
                            break;
                        case "WAL-Ranges":
                            result.Timeline = ReadWalRanges();
                            break;
                        case "Manifest-Checksum":
                            if (!Checksum.IsMatch(ReadString(true, 64))) throw Invalid();
                            checksumRead = true;
                            break;
                        default:
                            throw Invalid();
                    }
                    if (Take('}')) break;
                    Expect(',');
                }
                if (Peek() != -1 || seen.Count != 5 || result.SystemIdentifier == null || result.Timeline == null)
                    throw Invalid();
                return result;
            }

            private void ReadFiles()
            {
                Expect('[');
                if (Take(']')) return;
                while (true)
                {
                    if (Peek() != '{') throw Invalid();
                    SkipValue(3);
                    if (Take(']')) return;
                    Expect(',');
                }
            }

            private string ReadWalRanges()
            {
                Expect('[');
                Expect('{');
                var seen = new HashSet<string>(StringComparer.Ordinal);
                string timeline = null;
                while (true)
                {
                    string name = ReadString(true, 256);
                    if (!seen.Add(name)) throw Invalid();
                    Expect(':');
                    switch (name)
                    {
                        case "Timeline":
                            timeline = ReadNumber();
                            uint number;
                            if (timeline.Length > 10 || !PositiveInteger.IsMatch(timeline) ||
                                !uint.TryParse(timeline, NumberStyles.None, CultureInfo.InvariantCulture, out number))
                                throw Invalid();
                            break;
                        case "Start-LSN":
                        case "End-LSN":
                            if (!Lsn.IsMatch(ReadString(true, 17))) throw Invalid();
                            break;
                        default:
                            throw Invalid();
                    }
                    if (Take('}')) break;
                    Expect(',');
                }
                if (seen.Count != 3 || timeline == null) throw Invalid();
                // 原策略：跨时间线人工处理；PG不产生同时间线的重复范围。
                Expect(']');
                return timeline;
            }

            private void SkipValue(int depth)
            {
                if (depth > 64 || metadataMode && ++metadataNodes > 32768) throw Invalid();
                int token = Peek();
                switch (token)
                {
                    case '{':
                        var keys = metadataMode ? new HashSet<string>(StringComparer.OrdinalIgnoreCase) : null;
                        Expect('{');
                        if (Take('}')) return;
                        while (true)
                        {
                            string key = ReadString(metadataMode, 256);
                            if (metadataMode && (keys.Count >= 2048 || !keys.Add(key))) throw Invalid();
                            Expect(':');
                            SkipValue(depth + 1);
                            if (Take('}')) return;
                            Expect(',');
                        }
                    case '[':
                        Expect('[');
                        if (Take(']')) return;
                        while (true)
                        {
                            SkipValue(depth + 1);
                            if (Take(']')) return;
                            Expect(',');
                        }
                    case '"': ReadString(false, 1048576); return;
                    case 't': ReadLiteral("true"); return;
                    case 'f': ReadLiteral("false"); return;
                    case 'n': ReadLiteral("null"); return;
                    default:
                        if (token == '-' || token >= '0' && token <= '9') { ReadNumber(); return; }
                        throw Invalid();
                }
            }

            private string ReadNumber()
            {
                var text = new StringBuilder();
                int current = Peek();
                while (current == '-' || current == '+' || current == '.' || current == 'e' || current == 'E' ||
                    current >= '0' && current <= '9')
                {
                    if (text.Length >= 128) throw Invalid();
                    text.Append((char)reader.Read());
                    current = reader.Peek();
                }
                string number = text.ToString();
                if (!JsonNumber.IsMatch(number)) throw Invalid();
                return number;
            }

            private string ReadString(bool capture, int maximum)
            {
                Expect('"');
                StringBuilder text = capture ? new StringBuilder() : null;
                int length = 0;
                bool highSurrogate = false;
                while (true)
                {
                    int current = reader.Read();
                    if (current == '"')
                    {
                        if (highSurrogate) throw Invalid();
                        return capture ? text.ToString() : null;
                    }
                    if (current < 32) throw Invalid();
                    if (current == '\\')
                    {
                        int escaped = reader.Read();
                        switch (escaped)
                        {
                            case '"': case '\\': case '/': current = escaped; break;
                            case 'b': current = '\b'; break;
                            case 'f': current = '\f'; break;
                            case 'n': current = '\n'; break;
                            case 'r': current = '\r'; break;
                            case 't': current = '\t'; break;
                            case 'u':
                                current = 0;
                                for (int index = 0; index < 4; index++)
                                {
                                    int hex = reader.Read();
                                    int digit = hex >= '0' && hex <= '9' ? hex - '0' :
                                        hex >= 'a' && hex <= 'f' ? hex - 'a' + 10 :
                                        hex >= 'A' && hex <= 'F' ? hex - 'A' + 10 : -1;
                                    if (digit < 0) throw Invalid();
                                    current = current * 16 + digit;
                                }
                                break;
                            default: throw Invalid();
                        }
                    }
                    char character = (char)current;
                    if (highSurrogate)
                    {
                        if (!char.IsLowSurrogate(character)) throw Invalid();
                        highSurrogate = false;
                    }
                    else
                    {
                        if (char.IsLowSurrogate(character)) throw Invalid();
                        highSurrogate = char.IsHighSurrogate(character);
                    }
                    if (++length > maximum) throw Invalid();
                    if (capture) text.Append(character);
                }
            }

            private void ReadLiteral(string literal)
            {
                foreach (char character in literal)
                    if (reader.Read() != character) throw Invalid();
            }
            private int Peek()
            {
                int current;
                while ((current = reader.Peek()) == ' ' || current == '\t' || current == '\r' || current == '\n')
                    reader.Read();
                return current;
            }
            private void Expect(char character)
            {
                if (Peek() != character) throw Invalid();
                reader.Read();
            }
            private bool Take(char character)
            {
                if (Peek() != character) return false;
                reader.Read();
                return true;
            }
        }

        private sealed class ManifestHashStream : Stream
        {
            private readonly Stream source;
            private readonly SHA256 hash = SHA256.Create();
            private readonly Decoder decoder = new UTF8Encoding(false, true).GetDecoder();
            private readonly char[] characters = new char[4098];
            private readonly byte[] prefix = new byte[3];
            private int prefixCount;
            private bool eof;
            private bool finished;
            public long BytesRead { get; private set; }

            internal ManifestHashStream(Stream source) { this.source = source; }
            public override int Read(byte[] buffer, int offset, int count)
            {
                if (finished) throw Invalid();
                // 固定读取块；总清单字节不受小元数据配额限制。
                int read = source.Read(buffer, offset, Math.Min(count, 4096));
                if (count == 0) return 0;
                if (read == 0)
                {
                    decoder.GetChars(new byte[0], 0, 0, characters, 0, true);
                    eof = true;
                    return 0;
                }
                if (BytesRead > long.MaxValue - read) throw Invalid();
                for (int index = 0; prefixCount < prefix.Length && index < read; index++)
                    prefix[prefixCount++] = buffer[offset + index];
                if (prefixCount == 3 && prefix[0] == 0xef && prefix[1] == 0xbb && prefix[2] == 0xbf)
                    throw Invalid();
                decoder.GetChars(buffer, offset, read, characters, 0, false);
                hash.TransformBlock(buffer, offset, read, buffer, offset);
                BytesRead += read;
                Array.Clear(characters, 0, characters.Length);
                return read;
            }
            internal string Finish()
            {
                if (!eof || finished) throw Invalid();
                hash.TransformFinalBlock(new byte[0], 0, 0);
                finished = true;
                return BitConverter.ToString(hash.Hash).Replace("-", "").ToLowerInvariant();
            }
            protected override void Dispose(bool disposing)
            {
                try { if (disposing) hash.Dispose(); }
                finally
                {
                    Array.Clear(characters, 0, characters.Length);
                    Array.Clear(prefix, 0, prefix.Length);
                    base.Dispose(disposing);
                }
                // 外层using拥有FileStream；框架reader关闭不得提前替换文件句柄。
            }
            public override bool CanRead { get { return true; } }
            public override bool CanSeek { get { return false; } }
            public override bool CanWrite { get { return false; } }
            public override long Length { get { throw new NotSupportedException(); } }
            public override long Position
            {
                get { return BytesRead; }
                set { throw new NotSupportedException(); }
            }
            public override void Flush() { }
            public override long Seek(long offset, SeekOrigin origin) { throw new NotSupportedException(); }
            public override void SetLength(long value) { throw new NotSupportedException(); }
            public override void Write(byte[] buffer, int offset, int count) { throw new NotSupportedException(); }
        }
    }
}

namespace Eam.Deployment
{
    // Q-333：仅相对明确厂内来源的单次观测，不校时、不提供认证时间锚。
    public sealed class WindowsNtpSample
    {
        public string State { get; internal set; }
        public DateTimeOffset ObservedAt { get; internal set; }
        public double? OffsetSeconds { get; internal set; }
        public double? RoundTripSeconds { get; internal set; }
        public double? ErrorEstimateSeconds { get; internal set; }
    }

    public static class WindowsNtpProbe
    {
        // 固定协议/资源预算，不是1秒业务告警策略。
        const int PacketBytes = 48, Port = 123, ReceiveMillis = 2000;
        const long EraSeconds = 4294967296L;
        const double WallStability = 0.05;
        static readonly DateTimeOffset Epoch = new DateTimeOffset(1900, 1, 1, 0, 0, 0, TimeSpan.Zero);
        static readonly Regex PeerPattern = new Regex(@"\A(?:0|[1-9][0-9]{0,2})(?:\.(?:0|[1-9][0-9]{0,2})){3}\z", RegexOptions.CultureInvariant);

        public static WindowsNtpSample Sample(string peer)
        {
            try
            {
                byte[] addressBytes = PrivateAddress(peer);
                if (addressBytes == null) return Unavailable();
                var address = new System.Net.IPAddress(addressBytes);
                var target = new System.Net.IPEndPoint(address, Port);
                using (var socket = new System.Net.Sockets.Socket(System.Net.Sockets.AddressFamily.InterNetwork,
                        System.Net.Sockets.SocketType.Dgram, System.Net.Sockets.ProtocolType.Udp))
                {
                    socket.Connect(target); // 字面地址，无DNS/服务发现或后备。
                    socket.ReceiveTimeout = ReceiveMillis;
                    byte[] nonce = new byte[2];
                    using (var random = RandomNumberGenerator.Create()) random.GetBytes(nonce);
                    var timer = Stopwatch.StartNew();
                    DateTimeOffset sent = DateTimeOffset.UtcNow;
                    long ticks = sent.UtcDateTime.Ticks - Epoch.UtcDateTime.Ticks;
                    long seconds = FloorDivide(ticks, TimeSpan.TicksPerSecond);
                    ulong fraction = (ulong)(ticks - seconds * TimeSpan.TicksPerSecond) * (ulong)EraSeconds / (ulong)TimeSpan.TicksPerSecond;
                    ulong origin = ((ulong)(seconds & 0xffffffffL) << 32) | (fraction & 0xffff0000UL) | (((ulong)nonce[0] << 8) | (ulong)nonce[1]);
                    if (origin == 0) return Unavailable();
                    byte[] request = new byte[PacketBytes]; request[0] = 0x23;
                    Write64(request, 40, origin);
                    if (socket.Send(request) != PacketBytes) return Unavailable();
                    byte[] response = new byte[PacketBytes + 1];
                    System.Net.EndPoint sender = new System.Net.IPEndPoint(System.Net.IPAddress.Any, 0);
                    int count = socket.ReceiveFrom(response, ref sender);
                    DateTimeOffset received = DateTimeOffset.UtcNow;
                    timer.Stop();
                    var actual = sender as System.Net.IPEndPoint;
                    if (count != PacketBytes || actual == null || actual.Port != Port || !actual.Address.Equals(address)) return Unavailable();
                    return Decode(response, origin, sent, received, timer.Elapsed.TotalSeconds);
                }
            }
            catch { return Unavailable(); } // 不回显目标、原异常或报文，不改变系统时间。
        }

        static WindowsNtpSample Decode(byte[] data, ulong origin, DateTimeOffset sent, DateTimeOffset received, double elapsed)
        {
            int version = (data[0] >> 3) & 7, stratum = data[1];
            if ((data[0] >> 6) == 3 || (data[0] & 7) != 4 || (version != 3 && version != 4) || stratum < 1 || stratum > 15 ||
                Read64(data, 24) != origin || Read64(data, 16) == 0 || Read64(data, 32) == 0 || Read64(data, 40) == 0 ||
                !Finite(elapsed) || elapsed < 0 || elapsed > ReceiveMillis / 1000.0) return Unavailable();
            double wallElapsed = (received - sent).TotalSeconds;
            if (wallElapsed < 0 || Math.Abs(wallElapsed - elapsed) > WallStability) return Unavailable();
            DateTimeOffset reference = Timestamp(Read64(data, 16), received);
            DateTimeOffset serverReceived = Timestamp(Read64(data, 32), received);
            DateTimeOffset serverSent = Timestamp(Read64(data, 40), received);
            if (reference > serverSent || serverReceived > serverSent) return Unavailable();
            double roundTrip = wallElapsed - (serverSent - serverReceived).TotalSeconds;
            double offset = ((serverReceived - sent).TotalSeconds + (serverSent - received).TotalSeconds) / 2.0;
            double rootDelay = unchecked((int)Read32(data, 4)) / 65536.0;
            double rootDispersion = Read32(data, 8) / 65536.0;
            double precision = Math.Pow(2.0, unchecked((sbyte)data[3]));
            double estimate = elapsed / 2.0 + Math.Abs(rootDelay) / 2.0 + rootDispersion + precision + WallStability;
            if (!Finite(offset) || !Finite(roundTrip) || roundTrip < 0 || !Finite(estimate) || estimate < 0) return Unavailable();
            return new WindowsNtpSample { State = "AVAILABLE", ObservedAt = received,
                OffsetSeconds = offset, RoundTripSeconds = roundTrip, ErrorEstimateSeconds = estimate };
        }

        static DateTimeOffset Timestamp(ulong wire, DateTimeOffset anchor)
        {
            long rawSeconds = (long)(wire >> 32);
            long anchorSeconds = FloorDivide(anchor.UtcDateTime.Ticks - Epoch.UtcDateTime.Ticks, TimeSpan.TicksPerSecond);
            // 最近时代展开只在本机与实际参考相差小于68年时有效，不能识别任意年份错误。
            long era = FloorDivide(anchorSeconds - rawSeconds + EraSeconds / 2, EraSeconds);
            long seconds = rawSeconds + era * EraSeconds;
            long fractionTicks = (long)((wire & 0xffffffffUL) * (ulong)TimeSpan.TicksPerSecond / (ulong)EraSeconds);
            return Epoch.AddTicks(checked(seconds * TimeSpan.TicksPerSecond + fractionTicks));
        }

        static long FloorDivide(long value, long divisor)
        {
            long result = value / divisor;
            return value % divisor < 0 ? result - 1 : result;
        }
        static byte[] PrivateAddress(string value)
        {
            if (value == null || value.Length > 15 || !PeerPattern.IsMatch(value)) return null;
            string[] parts = value.Split('.'); byte[] result = new byte[4];
            for (int index = 0; index < 4; index++)
            {
                int octet;
                if (!int.TryParse(parts[index], NumberStyles.None, CultureInfo.InvariantCulture, out octet) || octet > 255) return null;
                result[index] = (byte)octet;
            }
            bool internalAddress = result[0] == 10 || (result[0] == 172 && result[1] >= 16 && result[1] <= 31) || (result[0] == 192 && result[1] == 168);
            return internalAddress && result[3] != 0 && result[3] != 255 ? result : null;
        }
        static uint Read32(byte[] data, int offset)
        {
            uint value = 0; for (int index = 0; index < 4; index++) value = (value << 8) | data[offset + index]; return value;
        }
        static ulong Read64(byte[] data, int offset)
        {
            ulong value = 0; for (int index = 0; index < 8; index++) value = (value << 8) | data[offset + index]; return value;
        }
        static void Write64(byte[] data, int offset, ulong value)
        {
            for (int index = 7; index >= 0; index--) { data[offset + index] = (byte)(value & 255); value >>= 8; }
        }
        static bool Finite(double value) { return !double.IsNaN(value) && !double.IsInfinity(value); }
        static WindowsNtpSample Unavailable() { return new WindowsNtpSample { State = "UNAVAILABLE", ObservedAt = DateTimeOffset.UtcNow }; }
    }
}

namespace Eam.Deployment
{
    public sealed class WindowsNasCapacitySample
    {
        public ulong CapacityBytes { get; internal set; }
        public ulong FreeBytes { get; internal set; }
        public ulong VolumeFreeBytes { get; internal set; }
    }

    // Q-336：只读明确UNC，保留调用者配额语义，不查询物理设备或遍历文件。
    public static class WindowsNasCapacityProbe
    {
        [System.Runtime.InteropServices.DllImport("kernel32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode,
            ExactSpelling = true, SetLastError = true)]
        [return: System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.Bool)]
        private static extern bool GetDiskFreeSpaceExW(string directory, out ulong available, out ulong total, out ulong free);

        public static WindowsNasCapacitySample Sample(string directory)
        {
            if (directory == null || directory.Length > 1024 || !directory.StartsWith("\\\\", StringComparison.Ordinal) ||
                directory.StartsWith("\\\\?\\", StringComparison.Ordinal) || directory.StartsWith("\\\\.\\", StringComparison.Ordinal) ||
                directory.IndexOf('\0') >= 0)
                throw new InvalidOperationException("NAS采样必须使用明确普通UNC目录。");
            ulong available, total, free;
            if (!GetDiskFreeSpaceExW(directory.TrimEnd('\\') + "\\", out available, out total, out free) ||
                total == 0 || available > total || available > free)
                throw new InvalidOperationException("NAS调用者空间采样不可用。");
            return new WindowsNasCapacitySample { CapacityBytes = total, FreeBytes = available, VolumeFreeBytes = free };
        }
    }
}