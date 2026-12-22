import SparkMD5 from 'spark-md5';

/**
 * 计算文件内容指纹（MD5），用于上传前的秒传/去重判定。
 * 【要点·指纹计算】SparkMD5 按 2MB 分块增量 append——内存里永远只有一块，1GB 文件也不会把浏览器算爆；
 * 上传(5MB/片)与指纹(2MB/片)分块大小不同，互不影响。
 *
 * 按 2MB 分块增量读取并追加到 SparkMD5，避免把整个大文件一次性读进内存。
 *
 * @param {File} file 待计算的文件
 * @param {(percent: number) => void} [onProgress] 进度回调（0-100，可选）
 * @returns {Promise<string>} 32 位小写十六进制 MD5
 */
export function fileMd5(file, onProgress) {
  const chunkSize = 2 * 1024 * 1024;
  const totalChunks = Math.max(1, Math.ceil(file.size / chunkSize));
  const spark = new SparkMD5.ArrayBuffer();
  const reader = new FileReader();
  let current = 0;

  return new Promise((resolve, reject) => {
    reader.onload = (event) => {
      spark.append(event.target.result);
      current += 1;
      if (onProgress) {
        onProgress(Math.round((current / totalChunks) * 100));
      }
      if (current < totalChunks) {
        readNext();
      } else {
        resolve(spark.end());
      }
    };
    reader.onerror = () => reject(reader.error || new Error('读取文件失败'));

    function readNext() {
      const start = current * chunkSize;
      reader.readAsArrayBuffer(file.slice(start, Math.min(start + chunkSize, file.size)));
    }

    readNext();
  });
}
