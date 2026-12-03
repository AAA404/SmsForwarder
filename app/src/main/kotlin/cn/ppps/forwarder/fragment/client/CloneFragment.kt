package cn.ppps.forwarder.fragment.client

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import cn.ppps.forwarder.App
import cn.ppps.forwarder.R
import cn.ppps.forwarder.activity.MainActivity
import cn.ppps.forwarder.core.BaseFragment
import cn.ppps.forwarder.databinding.FragmentClientCloneBinding
import cn.ppps.forwarder.entity.CloneInfo
import cn.ppps.forwarder.utils.BackupUtils
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.XToastUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonDeserializer
import com.hjq.permissions.OnPermissionCallback
import com.hjq.permissions.XXPermissions
import com.hjq.permissions.permission.PermissionLists
import com.hjq.permissions.permission.base.IPermission
import com.xuexiang.xaop.annotation.SingleClick
import com.xuexiang.xpage.annotation.Page
import com.xuexiang.xrouter.utils.TextUtils
import com.xuexiang.xui.utils.CountDownButtonHelper
import com.xuexiang.xui.widget.actionbar.TitleBar
import com.xuexiang.xutil.file.FileIOUtils
import com.xuexiang.xutil.file.FileUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date

@Suppress("PrivatePropertyName")
@Page(name = "一键换新机")
class CloneFragment : BaseFragment<FragmentClientCloneBinding?>(), View.OnClickListener {

    private val TAG: String = CloneFragment::class.java.simpleName
    private var backupPath: String? = null
    private val backupFile = "SmsForwarder.json"
    private var exportCountDownHelper: CountDownButtonHelper? = null
    private var importCountDownHelper: CountDownButtonHelper? = null
    private var importSuccessDialog: AlertDialog? = null

    override fun viewBindingInflate(
        inflater: LayoutInflater,
        container: ViewGroup,
    ): FragmentClientCloneBinding {
        return FragmentClientCloneBinding.inflate(inflater, container, false)
    }

    override fun initTitle(): TitleBar? {
        val titleBar = super.initTitle()!!.setImmersive(false)
        titleBar.setTitle(R.string.ui_clone_title)
        return titleBar
    }

    override fun initViews() {
        XXPermissions.with(this)
            .permission(PermissionLists.getManageExternalStoragePermission())
            .request(object : OnPermissionCallback {
                @SuppressLint("SetTextI18n")
                override fun onResult(grantedList: MutableList<IPermission>, deniedList: MutableList<IPermission>) {
                    if (!isAdded || binding == null) return
                    val allGranted = deniedList.isEmpty()
                    if (!allGranted) {
                        val doNotAskAgain = XXPermissions.isDoNotAskAgainPermissions(requireActivity(), deniedList)
                        if (doNotAskAgain) {
                            XToastUtils.error(R.string.toast_denied_never)
                            XXPermissions.startPermissionActivity(requireContext(), deniedList)
                        }
                        binding?.tvBackupPath?.text = getString(R.string.storage_permission_tips)
                        return
                    }
                    backupPath = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path
                    binding?.tvBackupPath?.text = backupPath + File.separator + backupFile
                }
            })

        exportCountDownHelper = CountDownButtonHelper(binding!!.btnExport, 3)
        exportCountDownHelper!!.setOnCountDownListener(object : CountDownButtonHelper.OnCountDownListener {
            override fun onCountDown(time: Int) {
                binding?.btnExport?.text = String.format(getString(R.string.seconds_n), time)
            }

            override fun onFinished() {
                binding?.btnExport?.text = getString(R.string.export)
            }
        })
        importCountDownHelper = CountDownButtonHelper(binding!!.btnImport, 3)
        importCountDownHelper!!.setOnCountDownListener(object : CountDownButtonHelper.OnCountDownListener {
            override fun onCountDown(time: Int) {
                binding?.btnImport?.text = String.format(getString(R.string.seconds_n), time)
            }

            override fun onFinished() {
                binding?.btnImport?.text = getString(R.string.imports)
            }
        })
    }

    override fun initListeners() {
        binding!!.btnExport.setOnClickListener(this)
        binding!!.btnImport.setOnClickListener(this)
    }

    @SingleClick
    override fun onClick(v: View) {
        when (v.id) {
            R.id.btn_export -> {
                val path = backupPath
                if (path.isNullOrEmpty()) {
                    XToastUtils.error(getString(R.string.storage_permission_tips))
                    return
                }
                binding?.tvExport?.setText(R.string.old_mobile_phone)
                exportCountDownHelper?.start()
                val exportSucceededMsg = getString(R.string.export_succeeded)
                val exportFailedMsg = getString(R.string.export_failed)
                val exportFailedTipsFmt = getString(R.string.export_failed_tips)

                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val written = withContext(Dispatchers.IO) {
                            val file = File(path + File.separator + backupFile)
                            FileUtils.createFileByDeleteOldFile(file)
                            val cloneInfo = BackupUtils.exportSettings()
                            val jsonStr = Gson().toJson(cloneInfo)
                            Log.d(TAG, "export backup size=${jsonStr.length}")
                            FileIOUtils.writeFileFromString(file, jsonStr)
                        }
                        if (!isAdded || binding == null) return@launch
                        if (written) {
                            binding?.tvExport?.setText(R.string.old_mobile_phone)
                            XToastUtils.success(exportSucceededMsg)
                        } else {
                            XToastUtils.error(exportFailedMsg)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (!isAdded || binding == null) return@launch
                        XToastUtils.error(String.format(exportFailedTipsFmt, e.message))
                    }
                }
            }

            R.id.btn_import -> {
                val path = backupPath
                if (path.isNullOrEmpty()) {
                    XToastUtils.error(getString(R.string.storage_permission_tips))
                    return
                }
                importCountDownHelper?.start()
                val fileNotExistMsg = getString(R.string.import_failed_file_not_exist)
                val importFailedMsg = getString(R.string.import_failed)
                val importFailedTipsFmt = getString(R.string.import_failed_tips)

                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val restored = withContext(Dispatchers.IO) {
                            val file = File(path + File.separator + backupFile)
                            if (!FileUtils.isFileExists(file)) {
                                throw IllegalStateException(fileNotExistMsg)
                            }
                            val jsonStr = FileIOUtils.readFile2String(file)
                            Log.d(TAG, "import backup size=${jsonStr?.length ?: 0}")
                            if (TextUtils.isEmpty(jsonStr)) {
                                throw IllegalStateException(importFailedMsg)
                            }

                            val builder = GsonBuilder()
                            builder.registerTypeAdapter(Date::class.java, JsonDeserializer<Any?> { _, _, _ -> Date() })
                            val gson = builder.create()
                            val cloneInfo = runCatching {
                                gson.fromJson(jsonStr, CloneInfo::class.java)
                            }.getOrNull() ?: throw IllegalStateException(importFailedMsg)

                            BackupUtils.compareVersion(cloneInfo)
                            BackupUtils.restoreSettings(cloneInfo)
                        }
                        if (!isAdded || binding == null) return@launch
                        if (restored) {
                            importSuccessDialog?.dismiss()
                            importSuccessDialog = MaterialAlertDialogBuilder(requireContext())
                                .setTitle(R.string.ui_clone_title)
                                .setMessage(R.string.import_succeeded)
                                .setCancelable(false)
                                .setPositiveButton(R.string.confirm) { _, _ ->
                                    val intent = Intent(App.context, MainActivity::class.java)
                                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                                    startActivity(intent)
                                }
                                .show()
                        } else {
                            XToastUtils.error(importFailedMsg)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IllegalStateException) {
                        if (!isAdded || binding == null) return@launch
                        XToastUtils.error(e.message ?: importFailedMsg)
                    } catch (e: Exception) {
                        if (!isAdded || binding == null) return@launch
                        XToastUtils.error(String.format(importFailedTipsFmt, e.message))
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        importSuccessDialog?.dismiss()
        importSuccessDialog = null
        exportCountDownHelper?.recycle()
        importCountDownHelper?.recycle()
        super.onDestroyView()
    }
}
