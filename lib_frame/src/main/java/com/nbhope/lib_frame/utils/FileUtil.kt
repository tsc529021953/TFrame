package com.nbhope.lib_frame.utils

import android.content.Context
import android.text.TextUtils
import com.nbhope.lib_frame.bean.FileBean
import java.io.*

/**
 *Created by ywr on 2021/11/12 9:38
 */
object FileUtil {

    val VIDEO_EXTENSIONS = arrayListOf("mp4", "mkv", "avi", "mov", "flv", "wmv", "3gp")
    val PICTURES_EXTENSIONS = arrayListOf(".jpg", ".png")
    val TEXT_EXTENSIONS = arrayListOf(".txt", ".log")

    /**
     * 文件名排序比较器:拼音序(英文在前、中文按拼音),连续数字段按自然序(img_2 < img_10)
     */
    private val fileNameCollator = java.text.Collator.getInstance(java.util.Locale.CHINESE)

    /**
     * 按数字/非数字切段,用于自然序比较
     */
    private fun tokenizeName(s: String): List<String> {
        val tokens = mutableListOf<String>()
        var i = 0
        while (i < s.length) {
            val digit = s[i].isDigit()
            val start = i
            while (i < s.length && s[i].isDigit() == digit) i++
            tokens.add(s.substring(start, i))
        }
        return tokens
    }

    /**
     * 名称比较:非数字段按拼音(Collator,英文在前、中文按拼音混排),
     * 数字段去掉前导零后按数值比较(img_2 < img_10);拼音完全一致时按原文兜底,保证结果稳定
     */
    @JvmStatic
    fun compareFileName(a: String, b: String): Int {
        val ta = tokenizeName(a)
        val tb = tokenizeName(b)
        val n = minOf(ta.size, tb.size)
        for (i in 0 until n) {
            val xa = ta[i]
            val xb = tb[i]
            if (xa[0].isDigit() && xb[0].isDigit()) {
                val na = xa.trimStart('0')
                val nb = xb.trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                if (na != nb) return na.compareTo(nb)
            } else {
                val c = fileNameCollator.compare(xa, xb)
                if (c != 0) return c
            }
        }
        if (ta.size != tb.size) return ta.size - tb.size
        // 分段比较全部相等(如 "01" 与 "1"):按拼音整体兜底
        return fileNameCollator.compare(a, b)
    }

    @JvmStatic
    fun isFileExist(filePath: String?): Boolean {
        if (TextUtils.isEmpty(filePath)) {
            return false
        }

        val file: File = File(filePath)
        return file.exists() && file.isFile
    }

    @JvmStatic
    fun deleteFile(path: String?): Boolean {

        if (TextUtils.isEmpty(path)) {
            return true
        }

        val file: File = File(path)
        if (!file.exists()) {
            return true
        }
        if (file.isFile) {
            return file.delete()
        }
        if (!file.isDirectory) {
            return false
        }
        for (f in file.listFiles()) {
            if (f.isFile) {
                f.delete()
            } else if (f.isDirectory) {
                deleteFile(f.absolutePath)
            }
        }
        return file.delete()
    }

    @JvmStatic
    suspend fun readFile(filePath: String?): String? {
        val file = File(filePath)
        if (!file.exists()) return null
        var sb = StringBuilder()
        try {
            val fr = InputStreamReader(FileInputStream(filePath), "UTF-8")
            val br = BufferedReader(fr)
            var line: String?
            while (br.readLine().also { line = it } != null) {
                sb.append(line)
            }
            br.close()
        } catch (e: IOException) {
            e.printStackTrace()
        }
        
        // 如果所有编码都失败，返回 UTF-8 的结果
        return try {
            val sb = StringBuilder()
            InputStreamReader(FileInputStream(file), "UTF-8").use { reader ->
                BufferedReader(reader).use { br ->
                    var line: String?
                    while (br.readLine().also { line = it } != null) {
                        sb.append(line).append("\n")
                    }
                }
            }
            sb.toString()
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    @JvmStatic
    fun copyAssetFile(context: Context, fileName: String, targetFilePath: String): String? {
        var `is`: InputStream? = null
        var os: FileOutputStream? = null
        try {
            `is` = context.getAssets().open(fileName)
            if (!File(targetFilePath).parentFile.exists()) {
                File(targetFilePath).parentFile.mkdirs()
            }
            os = FileOutputStream(targetFilePath)
            val buffer = ByteArray(1024)
            var len: Int
            while (`is`.read(buffer).also { len = it } != -1) {
                os.write(buffer, 0, len)
            }
            os.flush()
        } catch (e: IOException) {
            e.printStackTrace()
        } finally {
            try {
                `is`?.close()
                os?.close()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        return targetFilePath
    }

    fun getDicVideoImageByExs(path: String): List<File> {
        // 合并到新列表:不能 addAll 到静态 VIDEO_EXTENSIONS,那会原地修改共享常量,
        // 重复调用持续膨胀,并污染其他按 VIDEO_EXTENSIONS 过滤"视频列表"的调用方
        val exs = VIDEO_EXTENSIONS + PICTURES_EXTENSIONS
        System.out.println("getDicVideoImageByExs exs ${exs.size}")
        return getDicFilesByExs(exs, path)
    }

    fun getDicFileBeansByExs(exs: List<String>, path: String): List<FileBean> {
        val files = mutableListOf<FileBean>()
        val directory = File(path)
        if (directory.exists() && directory.isDirectory) {
            val fileList = directory.listFiles()
            if (fileList!= null) {
                for (file in fileList) {
                    if (file.isDirectory) {
                        // 如果是目录，则递归调用该方法
//                        files.addAll(getVideoFiles(file.absolutePath))
                    } else {
                        // 如果是文件，则检查扩展名是否为视频文件
                        val fileName = file.name.lowercase()
                        System.out.println("fileName $fileName")
                        if (exs.any { fileName.endsWith(it) }) {
                            val bean = FileBean()
                            bean.name = file.nameWithoutExtension
                            bean.path = file.path
                            files.add(bean)
                        }
                    }
                }
            }
        }
        // 统一按文件名 A-Z 排序:拼音序 + 数字自然序,屏蔽 listFiles() 的文件系统内部顺序
        files.sortWith { a, b -> compareFileName(a.name, b.name) }
        return files
    }

    fun getDicFilesByExs(exs: List<String>, path: String): List<File> {
        val files = mutableListOf<File>()
        val directory = File(path)
        if (directory.exists() && directory.isDirectory) {
            val fileList = directory.listFiles()
            System.out.println("getDicFilesByExs exs ${directory.absolutePath} ${fileList?.size}")
            if (fileList!= null) {
                for (file in fileList) {
                    if (file.isDirectory) {
                        // 如果是目录，则递归调用该方法
//                        files.addAll(getVideoFiles(file.absolutePath))
                    } else {
                        // 如果是文件，则检查扩展名是否为视频文件
                        val fileName = file.name.lowercase()
                        System.out.println("fileName $fileName")
                        if (exs.any { fileName.endsWith(it) }) {
                            files.add(file)
                        }
                    }
                }
            }
        }
        // 统一按文件名 A-Z 排序:拼音序 + 数字自然序,屏蔽 listFiles() 的文件系统内部顺序
        files.sortWith { a, b -> compareFileName(a.name, b.name) }
        return files
    }

    @JvmStatic
    fun getFromAssets(fileName: String, content: Context): String? {
        return try {
            val inputReader = InputStreamReader(content.resources.assets.open(fileName))
            val bufReader = BufferedReader(inputReader)
            var line: String? = ""
            var res: String? = ""
            while (bufReader.readLine().also { line = it } != null) res += line
            res
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun getPath(root: String): String? {
        var path = "$root.png"
        if (!File(path).exists()) {
            path = "$root.jpg"
            if (!File(path).exists()) {
                path = "$root.bmp"
                if (!File(path).exists()) return null
            }
        }

        return path
    }

}
